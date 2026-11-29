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

package com.wire.kalium.logic.configuration.notification

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.map
import com.wire.kalium.common.functional.onSuccess
import com.wire.kalium.common.error.wrapStorageRequest
import com.wire.kalium.persistence.client.TokenStorage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * @property generation increases every time the app saves a different token, see [NotificationTokenRepository].
 */
internal data class NotificationToken(
    val token: String,
    val transport: String,
    val applicationId: String,
    val generation: Long = 0,
)

/**
 * @property generation the generation of the stored token
 * @property changed whether the save replaced a different token; saving the same token again keeps its generation
 */
internal data class SavedNotificationToken(val generation: Long, val changed: Boolean)

internal interface NotificationTokenRepository {

    fun persistNotificationToken(token: String, transport: String, applicationId: String): Either<StorageFailure, SavedNotificationToken>
    fun getNotificationToken(): Either<StorageFailure, NotificationToken>

    /**
     * Generation of the last different token this process saved (`null` before the first one). Lets every running
     * account react to a new token even if announcing it to that account failed.
     */
    fun observeSavedTokenGeneration(): Flow<Long?>
}

internal class NotificationTokenDataSource(
    private val tokenStorage: TokenStorage,
    private val savedGenerations: MutableStateFlow<Long?> = SavedNotificationTokenGenerations,
) : NotificationTokenRepository {

    override fun persistNotificationToken(
        token: String,
        transport: String,
        applicationId: String
    ): Either<StorageFailure, SavedNotificationToken> = wrapStorageRequest {
        val changed = tokenStorage.saveToken(token, transport, applicationId)
        SavedNotificationToken(generation = tokenStorage.getToken()?.generation ?: 0, changed = changed)
    }.onSuccess { if (it.changed) savedGenerations.value = it.generation }

    override fun observeSavedTokenGeneration(): Flow<Long?> = savedGenerations.asStateFlow()

    override fun getNotificationToken(): Either<StorageFailure, NotificationToken> = wrapStorageRequest {
        tokenStorage.getToken()
    }.map {
        with(it) { NotificationToken(token, transport, applicationId, generation) }
    }
}

/** Process-wide like the stored token itself; the data source is created anew for every use. */
private val SavedNotificationTokenGenerations = MutableStateFlow<Long?>(null)
