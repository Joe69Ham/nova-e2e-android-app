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
        // Saving the same token again changes nothing, so repeated saves cannot bypass an app-not-found backoff.
        // Accounts that still have to register it do so on their own: they compare the generation they registered.
        if (!saved.changed) return Result.Success
        observeValidAccounts()
            .first()
            .forEach { (selfUser, _) ->
                try {
                    // Announces the new generation; a running registration restarts. If this fails, the account's
                    // updater still sees the new token (it observes the saves of this process and compares the
                    // generation it registered).
                    userSessionScopeProvider.open(selfUser.id) { pushTokenRepository }
                        .onNotificationTokenSaved(saved.generation)
                        .onFailure { kaliumLogger.e("$TAG Failed to announce the new notification token: $it") }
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

/** Process-wide, like the stored notification token. */
private val NotificationTokenSaveLock = Mutex()

public sealed class Result {
    public data object Success : Result()
    public sealed class Failure : Result() {
        public data class Generic(val failure: StorageFailure) : Failure()
    }
}
