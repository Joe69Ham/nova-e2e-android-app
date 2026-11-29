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

package com.wire.kalium.logic.feature.notificationToken

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.configuration.notification.NotificationToken
import com.wire.kalium.logic.configuration.notification.NotificationTokenRepository
import com.wire.kalium.logic.configuration.notification.SavedNotificationToken

/**
 * The globally stored notification token with the same generation rules as TokenStorageImpl:
 * a different token increases the generation, the same token keeps it.
 */
internal class FakeNotificationTokenRepository : NotificationTokenRepository {
    var token: NotificationToken? = null
        private set
    var readFailure: StorageFailure? = null
    var saveFailure: StorageFailure? = null
    var saves = 0
        private set

    override fun persistNotificationToken(token: String, transport: String, applicationId: String): Either<StorageFailure, SavedNotificationToken> {
        saveFailure?.let { return Either.Left(it) }
        saves++
        val current = this.token
        if (current != null && current.token == token && current.transport == transport && current.applicationId == applicationId) {
            return Either.Right(SavedNotificationToken(current.generation, changed = false))
        }
        val saved = NotificationToken(token, transport, applicationId, (current?.generation ?: 0) + 1)
        this.token = saved
        return Either.Right(SavedNotificationToken(saved.generation, changed = true))
    }

    override fun getNotificationToken(): Either<StorageFailure, NotificationToken> =
        readFailure?.let { Either.Left(it) } ?: token?.let { Either.Right(it) } ?: Either.Left(StorageFailure.DataNotFound)
}
