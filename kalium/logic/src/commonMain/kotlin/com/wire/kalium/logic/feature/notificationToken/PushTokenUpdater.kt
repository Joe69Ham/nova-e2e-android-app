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

import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.common.error.NetworkFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logger.obfuscateId
import com.wire.kalium.logic.configuration.notification.NotificationTokenRepository
import com.wire.kalium.logic.data.client.ClientRepository
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.common.functional.flatMap
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.isRight
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.network.exceptions.KaliumException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * Registers the native push token for the current client.
 *
 * When the backend answers `404 app-not-found` (e.g. the push bridge does not serve this account yet),
 * the persistent websocket is forced on and a per-account retry window is stored instead of disabling
 * native push forever. The window starts at [INITIAL_APP_NOT_FOUND_BACKOFF], doubles on every new
 * rejection and is capped at [MAX_APP_NOT_FOUND_BACKOFF]. Exactly one attempt is made once the window
 * has passed (at app start or while the process keeps running); a token refresh allows an attempt
 * right away. A successful registration clears the window and marks native push as supported again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PushTokenUpdater(
    private val clientRepository: ClientRepository,
    private val notificationTokenRepository: NotificationTokenRepository,
    private val pushTokenRepository: PushTokenRepository,
    private val sessionRepository: SessionRepository,
    private val userId: UserId,
    private val clock: Clock = Clock.System,
) {

    suspend fun monitorTokenChanges() {
        recoverLegacyNativePushOptOut()
        pushTokenRepository.observeUpdateFirebaseTokenFlag()
            .filter { it }
            .flatMapLatest { clientRepository.observeCurrentClientId().distinctUntilChanged() }
            .filterNotNull()
            .mapLatest { clientId ->
                var result: Either<CoreFailure, Unit>
                do {
                    awaitRetryWindow()
                    result = registerToken(clientId)
                    // app-not-found stored a new window: wait for it in this process too, one attempt per window.
                } while (result.isAppNotFoundAndHandled(clientId))
                result
            }
            .collect { result ->
                if (result.isRight()) {
                    kaliumLogger.i("$TAG Firebase token registered successfully")
                    onRegistrationSucceeded()
                }
            }
    }

    private suspend fun registerToken(clientId: ClientId): Either<CoreFailure, Unit> =
        notificationTokenRepository.getNotificationToken()
            .flatMap { notificationToken ->
                clientRepository.registerToken(
                    senderId = notificationToken.applicationId,
                    client = clientId.value,
                    token = notificationToken.token,
                    transport = notificationToken.transport
                )
            }
            .onFailure {
                kaliumLogger.i(
                    "$TAG Error while registering Firebase token " +
                            "for the client: ${clientId.toString().obfuscateId()} error: $it"
                )
            }

    private suspend fun Either<CoreFailure, Unit>.isAppNotFoundAndHandled(clientId: ClientId): Boolean {
        val failure = (this as? Either.Left)?.value ?: return false
        return handleAppNotFound(clientId, failure)
    }

    /**
     * Earlier versions stored `isNativePushSupportedByServer = false` and cleared the update flag forever
     * after app-not-found. Without a retry window that state is treated as an expired window: schedule
     * one new attempt. Afterwards either the registration succeeds (flag back to supported) or a window exists.
     */
    private suspend fun recoverLegacyNativePushOptOut() {
        val supported = sessionRepository.isNativePushSupportedByServer(userId).getOrElse { true }
        if (supported) return
        val backoff = pushTokenRepository.getNativePushRetryBackoff().getOrElse { return }
        if (backoff != null) return
        kaliumLogger.i("$TAG Native push was disabled permanently by an older version, retrying token registration once")
        pushTokenRepository.setUpdateFirebaseTokenFlag(true).onFailure {
            kaliumLogger.e("$TAG Failed to schedule native push retry: $it")
        }
    }

    /**
     * Suspends until no app-not-found retry window is pending. Old installations that only stored
     * `isNativePushSupportedByServer = false` have no window and therefore try once right away.
     * Clearing the window (token refresh) resumes immediately.
     */
    private suspend fun awaitRetryWindow() {
        pushTokenRepository.observeNativePushRetryAfter()
            .transformLatest { retryAfter ->
                val remaining = retryAfter?.let { it - clock.now() } ?: Duration.ZERO
                if (remaining > Duration.ZERO) {
                    kaliumLogger.i("$TAG Native push was rejected with app-not-found, next attempt in $remaining")
                    delay(remaining)
                }
                emit(Unit)
            }
            .first()
    }

    private suspend fun onRegistrationSucceeded() {
        pushTokenRepository.setUpdateFirebaseTokenFlag(false)
        pushTokenRepository.clearNativePushRetryWindow().onFailure {
            kaliumLogger.e("$TAG Failed to clear native push retry window: $it")
        }
        // The persistent websocket stays as it is: it is a user-visible setting and keeping it on is the safe side.
        val supported = sessionRepository.isNativePushSupportedByServer(userId).getOrElse { false }
        if (!supported) {
            sessionRepository.setNativePushSupportedByServer(userId, true).onFailure {
                kaliumLogger.e("$TAG Failed to persist native push supported flag: $it")
            }
        }
    }

    /**
     * @return true if [failure] was app-not-found and a retry window was stored.
     */
    private suspend fun handleAppNotFound(clientId: ClientId, failure: CoreFailure): Boolean {
        val networkFailure = failure as? NetworkFailure ?: return false
        if (!networkFailure.isAppNotFoundError()) {
            return false
        }

        // Enable WebSocket FIRST — ensures the user always has a notification channel
        // even if the process dies before we finish persisting the retry window.
        sessionRepository.updatePersistentWebSocketStatus(userId, true).onFailure {
            kaliumLogger.e(
                "$TAG Failed to force persistent websocket: $it. " +
                        "User may not receive notifications until this is resolved."
            )
        }
        // No global isNativePushSupportedByServer = false any more: the rejection is per account
        // (the push bridge decides per user) and is tracked by the per-account retry window.

        val previousBackoff = pushTokenRepository.getNativePushRetryBackoff().getOrElse { null }
        val backoff = nextAppNotFoundBackoff(previousBackoff)
        kaliumLogger.i(
            "$TAG Backend doesn't support native push for client ${clientId.toString().obfuscateId()}, " +
                    "forcing persistent websocket and retrying token registration in $backoff"
        )
        // The update flag stays set, so the pending registration survives restarts and runs once the window passed.
        return pushTokenRepository.setNativePushRetryWindow(clock.now() + backoff, backoff).onFailure {
            kaliumLogger.e(
                "$TAG Failed to persist native push retry window: $it. " +
                        "Token registration will be retried on the next app start."
            )
        }.isRight()
    }

    private fun NetworkFailure.isAppNotFoundError(): Boolean {
        val invalidRequestError = (this as? NetworkFailure.ServerMiscommunication)?.kaliumException as? KaliumException.InvalidRequestError
            ?: return false
        return invalidRequestError.errorResponse.code == APP_NOT_FOUND_CODE &&
                invalidRequestError.errorResponse.label == APP_NOT_FOUND_LABEL
    }

    companion object {
        private const val TAG = "PushTokenUpdater"
        private const val APP_NOT_FOUND_CODE = 404
        private const val APP_NOT_FOUND_LABEL = "app-not-found"
        internal val INITIAL_APP_NOT_FOUND_BACKOFF: Duration = 1.days
        internal val MAX_APP_NOT_FOUND_BACKOFF: Duration = 7.days

        internal fun nextAppNotFoundBackoff(previous: Duration?): Duration =
            if (previous == null || previous <= Duration.ZERO) {
                INITIAL_APP_NOT_FOUND_BACKOFF
            } else {
                minOf(previous * 2, MAX_APP_NOT_FOUND_BACKOFF)
            }
    }
}
