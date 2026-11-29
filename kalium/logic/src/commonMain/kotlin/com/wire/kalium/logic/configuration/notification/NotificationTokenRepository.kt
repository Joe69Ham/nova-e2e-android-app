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
import com.wire.kalium.common.error.wrapStorageRequest
import com.wire.kalium.persistence.client.TokenStorage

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
}

internal class NotificationTokenDataSource(
    private val tokenStorage: TokenStorage
) : NotificationTokenRepository {

    override fun persistNotificationToken(
        token: String,
        transport: String,
        applicationId: String
    ): Either<StorageFailure, SavedNotificationToken> = wrapStorageRequest {
        val changed = tokenStorage.saveToken(token, transport, applicationId)
        SavedNotificationToken(generation = tokenStorage.getToken()?.generation ?: 0, changed = changed)
    }

    override fun getNotificationToken(): Either<StorageFailure, NotificationToken> = wrapStorageRequest {
        tokenStorage.getToken()
    }.map {
        with(it) { NotificationToken(token, transport, applicationId, generation) }
    }
}
