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
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import kotlinx.coroutines.flow.first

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
    private val userSessionScopeProvider: UserSessionScopeProvider
) : SaveNotificationTokenUseCase {

    override suspend operator fun invoke(
        token: String,
        type: String,
        applicationId: String
    ): Result =
        notificationTokenRepository.persistNotificationToken(token, type, applicationId).fold({
            Result.Failure.Generic(it)
        }, {
            // Every account must schedule registration even when the app token has not changed.
            observeValidAccounts()
                .first()
                .forEach { (selfUser, _) ->
                    try {
                        val pushTokenRepository = userSessionScopeProvider.open(selfUser.id) { pushTokenRepository }
                        // A new token may be accepted even if the backend rejected the last one with app-not-found.
                        pushTokenRepository.allowNativePushRetryNow().onFailure {
                            kaliumLogger.e("$TAG Failed to allow an immediate native push retry: $it")
                        }
                        pushTokenRepository.setUpdateFirebaseTokenFlag(true).onFailure {
                            kaliumLogger.e("$TAG Failed to schedule the token registration: $it")
                        }
                        // Restarts a registration that is already running, also when the flag was already set.
                        pushTokenRepository.markNotificationTokenRefreshed().onFailure {
                            kaliumLogger.e("$TAG Failed to signal the token refresh: $it")
                        }
                    } catch (_: AccountBusyException) {
                        // Another process holds it; the next token save marks it.
                    }
                }
            Result.Success
        })

    private companion object {
        const val TAG = "SaveNotificationTokenUseCase"
    }
}

public sealed class Result {
    public data object Success : Result()
    public sealed class Failure : Result() {
        public data class Generic(val failure: StorageFailure) : Failure()
    }
}
