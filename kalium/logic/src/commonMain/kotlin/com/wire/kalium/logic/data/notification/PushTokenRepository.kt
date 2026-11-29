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
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.error.wrapStorageNullableRequest
import com.wire.kalium.common.error.wrapStorageRequest
import com.wire.kalium.persistence.dao.MetadataDAO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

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

    /**
     * Observes the earliest time this account may retry native push registration after the backend
     * rejected it with `app-not-found`. `null` means a registration attempt is allowed right away.
     */
    fun observeNativePushRetryAfter(): Flow<Instant?>

    /**
     * Last backoff applied after an `app-not-found` rejection, or `null` if none is pending.
     */
    suspend fun getNativePushRetryBackoff(): Either<StorageFailure, Duration?>

    /**
     * Stores the backoff window after an `app-not-found` rejection: no new attempt before [retryAfter].
     */
    suspend fun setNativePushRetryWindow(retryAfter: Instant, backoff: Duration): Either<StorageFailure, Unit>

    /**
     * Allows an immediate registration attempt (e.g. after a token refresh) while keeping the
     * current backoff, so a repeated rejection keeps growing the window.
     */
    suspend fun allowNativePushRetryNow(): Either<StorageFailure, Unit>

    /**
     * Forgets any backoff, called once a registration succeeded.
     */
    suspend fun clearNativePushRetryWindow(): Either<StorageFailure, Unit>
}

internal class PushTokenDataSource internal constructor(private val metadataDAO: MetadataDAO) : PushTokenRepository {

    override suspend fun setUpdateFirebaseTokenFlag(shouldUpdate: Boolean) =
        wrapStorageRequest { metadataDAO.insertValue(shouldUpdate.toString(), SHOULD_UPDATE_FIREBASE_TOKEN_KEY) }

    override fun observeUpdateFirebaseTokenFlag() = metadataDAO.valueByKeyFlow(SHOULD_UPDATE_FIREBASE_TOKEN_KEY)
        .map {
            // if the flag is absent (null, or empty) it means it's a new user
            // so we need to register Firebase token for such a user too
            it.isNullOrEmpty() || it.toBoolean()
        }

    override fun observeNativePushRetryAfter(): Flow<Instant?> = metadataDAO.valueByKeyFlow(NATIVE_PUSH_RETRY_AFTER_KEY)
        .map { value -> value?.toLongOrNull()?.let { Instant.fromEpochMilliseconds(it) } }

    override suspend fun getNativePushRetryBackoff(): Either<StorageFailure, Duration?> = wrapStorageNullableRequest {
        metadataDAO.valueByKey(NATIVE_PUSH_RETRY_BACKOFF_KEY)?.toLongOrNull()?.milliseconds
    }

    override suspend fun setNativePushRetryWindow(retryAfter: Instant, backoff: Duration) = wrapStorageRequest {
        // Backoff first: if the process dies in between, the next rejection still grows the window.
        metadataDAO.insertValue(backoff.inWholeMilliseconds.toString(), NATIVE_PUSH_RETRY_BACKOFF_KEY)
        metadataDAO.insertValue(retryAfter.toEpochMilliseconds().toString(), NATIVE_PUSH_RETRY_AFTER_KEY)
    }

    override suspend fun allowNativePushRetryNow() = wrapStorageRequest {
        metadataDAO.deleteValue(NATIVE_PUSH_RETRY_AFTER_KEY)
    }

    override suspend fun clearNativePushRetryWindow() = wrapStorageRequest {
        metadataDAO.deleteValue(NATIVE_PUSH_RETRY_AFTER_KEY)
        metadataDAO.deleteValue(NATIVE_PUSH_RETRY_BACKOFF_KEY)
    }

    internal companion object {
        internal const val SHOULD_UPDATE_FIREBASE_TOKEN_KEY = "shouldUpdateFirebaseCloudToken"
        internal const val NATIVE_PUSH_RETRY_AFTER_KEY = "nativePushRetryAfterEpochMs"
        internal const val NATIVE_PUSH_RETRY_BACKOFF_KEY = "nativePushRetryBackoffMs"
    }
}
