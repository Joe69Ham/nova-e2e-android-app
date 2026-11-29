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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

/**
 * The globally stored notification token with the same generation rules as TokenStorageImpl:
 * a different token increases the generation, the same token keeps it, and the first token after nothing was stored
 * (first start or wiped storage) starts at a random value.
 */
internal class FakeNotificationTokenRepository(
    private val random: Random = Random.Default,
) : NotificationTokenRepository {
    var token: NotificationToken? = null
        private set
    var readFailure: StorageFailure? = null
    var saveFailure: StorageFailure? = null
    var saves = 0
        private set

    /** Fixes the generation the next first token starts at, instead of a random one. */
    var nextFirstGeneration: Long? = null
    private val savedGenerations = MutableStateFlow<Long?>(null)

    override fun persistNotificationToken(token: String, transport: String, applicationId: String): Either<StorageFailure, SavedNotificationToken> {
        saveFailure?.let { return Either.Left(it) }
        saves++
        val current = this.token
        if (current != null && current.token == token && current.transport == transport && current.applicationId == applicationId) {
            return Either.Right(SavedNotificationToken(current.generation, changed = false))
        }
        val generation = current?.generation?.plus(1) ?: (nextFirstGeneration?.also { nextFirstGeneration = null }
            ?: random.nextLong(1, Long.MAX_VALUE / 2))
        val saved = NotificationToken(token, transport, applicationId, generation)
        this.token = saved
        savedGenerations.value = generation
        return Either.Right(SavedNotificationToken(saved.generation, changed = true))
    }

    override fun getNotificationToken(): Either<StorageFailure, NotificationToken> =
        readFailure?.let { Either.Left(it) } ?: token?.let { Either.Right(it) } ?: Either.Left(StorageFailure.DataNotFound)

    override fun observeSavedTokenGeneration(): Flow<Long?> = savedGenerations

    /** The preferences holding the token were wiped (the generation starts again at a random value). */
    fun wipe() {
        token = null
    }
}
