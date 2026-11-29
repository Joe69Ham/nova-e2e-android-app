/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 */

package com.wire.kalium.logic.data.notification

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.error.wrapStorageNullableRequest
import com.wire.kalium.common.error.wrapStorageRequest
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.map
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.persistence.dao.MetadataDAO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * Native push registration state of one account, stored as one record so every transition is a single write.
 *
 * Token generations come from the globally stored notification token (they count its changes); client ids are the
 * account's own clients. A registration is needed while [pending] is set or while the generation and client that
 * were registered last differ from the current ones.
 */
@Serializable
internal data class NativePushState(
    /** An explicit registration request (new account, logout, update flag of older versions). */
    @SerialName("pending") val pending: Boolean = true,
    /** Changes with every explicit request; a result clears [pending] only if no newer request came in. */
    @SerialName("requestId") val requestId: Long = 0,
    /** Latest token generation a token save announced to this account. */
    @SerialName("tokenGeneration") val tokenGeneration: Long? = null,
    @SerialName("registeredClientId") val registeredClientId: String? = null,
    @SerialName("registeredGeneration") val registeredGeneration: Long? = null,
    /** Client and generation of the registration request that is running (or was interrupted). */
    @SerialName("attemptClientId") val attemptClientId: String? = null,
    @SerialName("attemptGeneration") val attemptGeneration: Long? = null,
    /** No new attempt before this time after `app-not-found`, for [retryClientId] and [retryGeneration] only. */
    @SerialName("retryAfterEpochMs") val retryAfterEpochMs: Long? = null,
    @SerialName("retryClientId") val retryClientId: String? = null,
    @SerialName("retryGeneration") val retryGeneration: Long? = null,
    /** Last `app-not-found` backoff; kept across token refreshes so repeated rejections keep growing it. */
    @SerialName("backoffMs") val backoffMs: Long? = null,
    /** This record replaced the state of an older version (whose one-time registration attempt it includes). */
    @SerialName("legacyRecoveryDone") val legacyRecoveryDone: Boolean = false,
    /** The app, not the user or MDM, turned the persistent websocket on after `app-not-found`. */
    @SerialName("webSocketAutoEnabled") val webSocketAutoEnabled: Boolean = false,
    /** Turning the persistent websocket on after `app-not-found` failed or its status was unknown; retried later. */
    @SerialName("webSocketFallbackPending") val webSocketFallbackPending: Boolean = false,
    /** A registration succeeded and its follow-up steps (websocket off, server flag) are not finished yet. */
    @SerialName("cleanupPending") val cleanupPending: Boolean = false,
)

/**
 * Result of a state transition: [newState] is written (unless `null` or unchanged) and [result] returned.
 */
internal data class NativePushStateTransition<T>(val newState: NativePushState?, val result: T)

internal interface PushTokenRepository {
    /**
     * Method responsible to observe the flag indicating if the firebase token should be registered via the ClientRepository.registerToken
     * next time the token changes.
     * @return [Flow] of [Boolean] that indicates if the firebase token should be registered.
     */
    fun observeUpdateFirebaseTokenFlag(): Flow<Boolean>

    /**
     * Method responsible to set the flag indicating if the firebase token should be registered via the ClientRepository.registerToken
     */
    suspend fun setUpdateFirebaseTokenFlag(shouldUpdate: Boolean): Either<StorageFailure, Unit>

    fun observeNativePushState(): Flow<NativePushState>

    suspend fun getNativePushState(): Either<StorageFailure, NativePushState>

    /**
     * Runs [transition] on the current state and writes the state it returns, serialized with every other transition
     * of this account (read-modify-write). [transition] must not call back into this repository.
     * @return the result of [transition], or the failure to read or write the state
     */
    suspend fun <T> updateNativePushState(
        transition: suspend (NativePushState) -> NativePushStateTransition<T>
    ): Either<StorageFailure, T>

    /**
     * The app saved a different notification token with [generation]: announces it to this account and drops its
     * retry window in the same step. A save of an older or the same generation changes nothing.
     */
    suspend fun onNotificationTokenSaved(generation: Long): Either<StorageFailure, Unit>
}

/**
 * @param stateMutex must be shared by all instances for the same account, see UserSessionScope.
 */
internal class PushTokenDataSource internal constructor(
    private val metadataDAO: MetadataDAO,
    private val stateMutex: Mutex = Mutex(),
) : PushTokenRepository {

    override fun observeUpdateFirebaseTokenFlag(): Flow<Boolean> =
        observeNativePushState().map { it.pending }.distinctUntilChanged()

    override suspend fun setUpdateFirebaseTokenFlag(shouldUpdate: Boolean): Either<StorageFailure, Unit> =
        updateNativePushState { state ->
            val newState = if (shouldUpdate) {
                state.copy(pending = true, requestId = newRequestId(state.requestId))
            } else {
                state.copy(pending = false)
            }
            NativePushStateTransition(newState, Unit)
        }

    override fun observeNativePushState(): Flow<NativePushState> =
        metadataDAO.valueByKeyFlow(NATIVE_PUSH_STATE_KEY).map { decodeOrMigrate(it) }.distinctUntilChanged()

    override suspend fun getNativePushState(): Either<StorageFailure, NativePushState> =
        wrapStorageNullableRequest { metadataDAO.valueByKey(NATIVE_PUSH_STATE_KEY) }.map { decodeOrMigrate(it) }

    override suspend fun <T> updateNativePushState(
        transition: suspend (NativePushState) -> NativePushStateTransition<T>
    ): Either<StorageFailure, T> = stateMutex.withLock {
        val current = when (val read = getNativePushState()) {
            is Either.Left -> return@withLock read
            is Either.Right -> read.value
        }
        val (newState, result) = transition(current)
        if (newState == null || newState == current) {
            Either.Right(result)
        } else {
            wrapStorageRequest {
                metadataDAO.insertValue(json.encodeToString(NativePushState.serializer(), newState), NATIVE_PUSH_STATE_KEY)
            }.map { result }
        }
    }

    override suspend fun onNotificationTokenSaved(generation: Long): Either<StorageFailure, Unit> =
        updateNativePushState { state ->
            val known = state.tokenGeneration
            val newState = if (known != null && known >= generation) {
                null
            } else {
                state.copy(tokenGeneration = generation, retryAfterEpochMs = null, retryClientId = null, retryGeneration = null)
            }
            NativePushStateTransition(newState, Unit)
        }

    /**
     * No record yet: a new account, an account whose metadata was cleared on logout, or an account of an older
     * version, which kept only the update flag (and possibly `isNativePushSupportedByServer = false` after
     * app-not-found). Nothing was registered by this version yet, so the account registers once in every case.
     */
    private suspend fun decodeOrMigrate(value: String?): NativePushState {
        if (value != null) {
            try {
                return json.decodeFromString(NativePushState.serializer(), value)
            } catch (e: SerializationException) {
                kaliumLogger.e("$TAG Broken native push state, registering again: $e")
            } catch (e: IllegalArgumentException) {
                kaliumLogger.e("$TAG Broken native push state, registering again: $e")
            }
        }
        val legacyFlag = wrapStorageNullableRequest { metadataDAO.valueByKey(SHOULD_UPDATE_FIREBASE_TOKEN_KEY) }
        val pending = legacyFlag.fold({ true }, { it.isNullOrEmpty() || it.toBoolean() })
        return NativePushState(pending = pending, legacyRecoveryDone = true)
    }

    private fun newRequestId(previous: Long): Long {
        var id = Random.nextLong()
        while (id == previous) id = Random.nextLong()
        return id
    }

    internal companion object {
        private const val TAG = "PushTokenDataSource"
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** Update flag of older versions, read once to create the first [NativePushState]. */
        internal const val SHOULD_UPDATE_FIREBASE_TOKEN_KEY = "shouldUpdateFirebaseCloudToken"
        internal const val NATIVE_PUSH_STATE_KEY = "nativePushState"
    }
}
