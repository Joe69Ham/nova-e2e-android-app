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
import com.wire.kalium.logic.configuration.notification.NotificationTokenRepository
import com.wire.kalium.logic.feature.AccountBusyException
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import com.wire.kalium.logic.feature.user.ObserveValidAccountsUseCase
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Saves the push notification token for the users registered in the device.
 */
public interface SaveNotificationTokenUseCase {
    /**
     * @param token the push notification token
     * @param type the type being ie: "GCM, APNS"
     * @param applicationId the application id (ie, internal) for which the token is valid
     * @return success after persisting the token and attempting to mark valid accounts for backend registration.
     * Failures to mark individual accounts are not propagated. Backend upload is asynchronous.
     */
    public suspend operator fun invoke(token: String, type: String, applicationId: String): Result
}

internal class SaveNotificationTokenUseCaseImpl(
    private val notificationTokenRepository: NotificationTokenRepository,
    private val observeValidAccounts: ObserveValidAccountsUseCase,
    private val userSessionScopeProvider: UserSessionScopeProvider,
    private val tokenSaveLock: Mutex = NotificationTokenSaveLock,
) : SaveNotificationTokenUseCase {

    override suspend operator fun invoke(
        token: String,
        type: String,
        applicationId: String
    ): Result {
        // Serialized: the generation of the stored token must grow by one per different token.
        val saved = tokenSaveLock.withLock { notificationTokenRepository.persistNotificationToken(token, type, applicationId) }
            .getOrElse { return Result.Failure.Generic(it) }
        observeValidAccounts()
            .first()
            .forEach { (selfUser, _) ->
                try {
                    val repository = userSessionScopeProvider.open(selfUser.id) { pushTokenRepository }
                    if (saved.changed) {
                        // Announces the new generation; a running registration restarts. If this fails, the account's
                        // updater still sees the new token (it observes the saves of this process and compares the
                        // generation it registered).
                        repository.onNotificationTokenSaved(saved.generation)
                    } else {
                        // Every account registers again even if the token did not change (the backend may have lost
                        // it). An app-not-found window of this token still applies: it does not depend on the request.
                        repository.setUpdateFirebaseTokenFlag(true)
                    }.onFailure { kaliumLogger.e("$TAG Failed to schedule the notification token registration: $it") }
                } catch (_: AccountBusyException) {
                    // Another process holds it; the account registers the new generation once it is opened.
                }
            }
        return Result.Success
    }

    private companion object {
        const val TAG = "SaveNotificationTokenUseCase"
    }
}

/**
 * Process-wide, like the stored notification token. Also held by PushTokenUpdater while it turns the websocket off
 * for the token it registered, so the token cannot change in between.
 */
internal val NotificationTokenSaveLock = Mutex()

public sealed class Result {
    public data object Success : Result()
    public sealed class Failure : Result() {
        public data class Generic(val failure: StorageFailure) : Failure()
    }
}
