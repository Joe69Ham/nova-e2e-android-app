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
    /**
     * Latest token generation a token save announced to this account. Only a trigger: generations are random after
     * the token storage was created again, so they are compared for equality, never ordered.
     */
    @SerialName("tokenGeneration") val tokenGeneration: Long? = null,
    @SerialName("registeredClientId") val registeredClientId: String? = null,
    @SerialName("registeredGeneration") val registeredGeneration: Long? = null,
    /**
     * No new attempt before this time after `app-not-found` (or a transient error right after its window), for
     * [retryClientId] and [retryGeneration] only.
     */
    @SerialName("retryAfterEpochMs") val retryAfterEpochMs: Long? = null,
    @SerialName("retryClientId") val retryClientId: String? = null,
    @SerialName("retryGeneration") val retryGeneration: Long? = null,
    /** Last `app-not-found` backoff; kept across token refreshes so repeated rejections keep growing it. */
    @SerialName("backoffMs") val backoffMs: Long? = null,
    /** Short retries after transient errors that followed an expired `app-not-found` window; reset with every window. */
    @SerialName("transientRetries") val transientRetries: Int = 0,
    /** The app, not the user or MDM, turned the persistent websocket on after `app-not-found`. */
    @SerialName("webSocketAutoEnabled") val webSocketAutoEnabled: Boolean = false,
    /**
     * The persistent websocket still has to be turned on after `app-not-found` (not done yet, failed, or its status was
     * unknown). [webSocketAutoEnabled] is written before the status itself, so a crash in between leaves this set.
     */
    @SerialName("webSocketFallbackPending") val webSocketFallbackPending: Boolean = false,
    /** A registration succeeded and its follow-up steps (websocket off, server flag) are not finished yet. */
    @SerialName("cleanupPending") val cleanupPending: Boolean = false,
    /**
     * Status the user or MDM chose that may not be written yet. Recorded in the same write that forgets the app's own
     * claims, before the status itself; whoever holds the websocket lock next writes it first (see
     * PersistentWebSocketStatusLock), so a failed status write is finished at the next start.
     */
    @SerialName("webSocketTarget") val webSocketTarget: Boolean? = null,
    /**
     * [webSocketTarget] was recorded by the build default (AlignPersistentWebSocketWithBuildDefaultUseCase), not by the
     * user or MDM. Such a target is only written while the build default still forces the websocket; a process without
     * it drops the target without changing the status.
     */
    @SerialName("webSocketTargetByBuildDefault") val webSocketTargetByBuildDefault: Boolean = false,
    /**
     * Only together with [webSocketTargetByBuildDefault]: the alignment was forced by the app at runtime (e.g. no Google
     * services on the device) while the fixed build default did not force the websocket. Such a target is also written
     * by a process without the fixed build default. Default `false`: a target stored before this field existed keeps
     * its meaning (recorded under the fixed build default). Cleared together with [webSocketTargetByBuildDefault].
     */
    @SerialName("webSocketTargetForcedAtRuntime") val webSocketTargetForcedAtRuntime: Boolean = false,
    /** Status MDM set for this account. The app never changes the websocket on its own while it is set. */
    @SerialName("webSocketMdm") val webSocketMdm: Boolean? = null,
    /**
     * The user turned the persistent websocket off. The app never turns it on again on its own (not even after
     * `app-not-found`) until the user turns it on again. Recorded with [webSocketTarget], so it holds across restarts
     * and failed status writes; MDM settings and the build default leave it as it is.
     */
    @SerialName("webSocketUserOff") val webSocketUserOff: Boolean = false,
    /** Counts user and MDM settings, so the app can tell whether one came in since it read the state. */
    @SerialName("webSocketSettingRevision") val webSocketSettingRevision: Long = 0,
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
     * The app saved a different notification token with [generation]: announces it to this account, which restarts
     * its registration. Generations are compared for equality only (they start at a random value after the token
     * storage was created again). Retry windows are bound to their generation and stay untouched, so a late
     * announcement cannot drop a window that was already stored for this very token.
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
            NativePushStateTransition(if (state.tokenGeneration == generation) null else state.copy(tokenGeneration = generation), Unit)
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
        return NativePushState(pending = pending)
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
