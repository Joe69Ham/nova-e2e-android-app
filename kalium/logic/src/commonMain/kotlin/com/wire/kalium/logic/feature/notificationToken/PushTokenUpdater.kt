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
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.getOrNull
import com.wire.kalium.common.functional.isRight
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logger.obfuscateId
import com.wire.kalium.logic.configuration.notification.NotificationToken
import com.wire.kalium.logic.configuration.notification.NotificationTokenRepository
import com.wire.kalium.logic.data.client.ClientRepository
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.network.exceptions.KaliumException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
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
 * right away. A successful registration clears the window and marks native push as supported again,
 * and turns the persistent websocket off again if this class (not the user) had turned it on.
 *
 * A token refresh restarts a running registration. A result for a token that was replaced in the
 * meantime never clears the pending flag or stores a window for the new token.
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
        combine(
            pushTokenRepository.observeUpdateFirebaseTokenFlag(),
            pushTokenRepository.observeNotificationTokenRefreshes(),
        ) { pending, refreshId -> pending to refreshId }
            .distinctUntilChanged()
            // Every refresh restarts the pipeline; "not pending" and "no client" cancel a waiting retry.
            .flatMapLatest { (pending, _) ->
                if (pending) clientRepository.observeCurrentClientId().distinctUntilChanged() else flowOf(null)
            }
            .mapLatest { clientId -> clientId?.let { registerUntilSettled(it) } }
            .filterNotNull()
            .collect { registeredToken ->
                kaliumLogger.i("$TAG Firebase token registered successfully")
                onRegistrationSucceeded(registeredToken)
            }
    }

    /**
     * @return the token that was registered, or `null` if the registration failed with an error that is
     * retried on the next app start or token refresh.
     */
    private suspend fun registerUntilSettled(clientId: ClientId): NotificationToken? {
        // A failed websocket fallback must not wait for the next rejection, which may be days away.
        retryPendingWebSocketFallback()
        while (true) {
            awaitRetryWindow()
            val token = notificationTokenRepository.getNotificationToken().getOrElse {
                kaliumLogger.i("$TAG No notification token to register yet: $it")
                return null
            }
            val result = registerToken(clientId, token)
            if (isTokenReplaced(token)) {
                kaliumLogger.i("$TAG Notification token changed during registration, registering the new one")
                continue
            }
            if (result.isRight()) return token
            val failure = (result as Either.Left).value
            when (val outcome = withContext(NonCancellable) { handleAppNotFound(clientId, failure, token) }) {
                AppNotFoundOutcome.NotAppNotFound -> return null
                AppNotFoundOutcome.WindowStored, AppNotFoundOutcome.TokenReplaced -> continue
                is AppNotFoundOutcome.WindowNotStored -> {
                    // Keep the load bounded in this process even though the window could not be persisted.
                    delay(outcome.backoff)
                }
            }
        }
    }

    private fun isTokenReplaced(sent: NotificationToken): Boolean =
        notificationTokenRepository.getNotificationToken().getOrNull().let { current -> current != null && current != sent }

    private suspend fun registerToken(clientId: ClientId, notificationToken: NotificationToken): Either<CoreFailure, Unit> =
        clientRepository.registerToken(
            senderId = notificationToken.applicationId,
            client = clientId.value,
            token = notificationToken.token,
            transport = notificationToken.transport
        ).onFailure {
            kaliumLogger.i(
                "$TAG Error while registering Firebase token " +
                        "for the client: ${clientId.toString().obfuscateId()} error: $it"
            )
        }

    /**
     * Earlier versions stored `isNativePushSupportedByServer = false` and cleared the update flag forever
     * after app-not-found. That server flag is shared by all accounts of a backend, so another account may
     * have set it back to `true` already. Every account therefore schedules exactly one new attempt, tracked
     * by its own marker, unless the new retry window already manages its state.
     */
    private suspend fun recoverLegacyNativePushOptOut() {
        val done = pushTokenRepository.isNativePushLegacyRecoveryDone().getOrElse {
            kaliumLogger.e("$TAG Failed to read native push recovery marker: $it")
            return
        }
        if (done) return
        val backoff = pushTokenRepository.getNativePushRetryBackoff().getOrElse {
            kaliumLogger.e("$TAG Failed to read native push retry backoff: $it")
            return
        }
        if (backoff == null && !pushTokenRepository.observeUpdateFirebaseTokenFlag().first()) {
            kaliumLogger.i("$TAG Scheduling one native push registration to recover from an older permanent opt-out")
            pushTokenRepository.setUpdateFirebaseTokenFlag(true).onFailure {
                kaliumLogger.e("$TAG Failed to schedule native push retry: $it")
                return
            }
        }
        pushTokenRepository.setNativePushLegacyRecoveryDone().onFailure {
            kaliumLogger.e("$TAG Failed to persist native push recovery marker: $it")
        }
    }

    /**
     * Suspends until no app-not-found retry window is pending. Clearing the window (token refresh) resumes
     * immediately. The remaining time is capped by the stored backoff (at most [MAX_APP_NOT_FOUND_BACKOFF]),
     * so a clock that was set back or a broken stored value cannot block the registration for longer.
     */
    private suspend fun awaitRetryWindow() {
        pushTokenRepository.observeNativePushRetryAfter()
            .transformLatest { retryAfter ->
                val remaining = retryAfter?.let { it - clock.now() } ?: Duration.ZERO
                if (remaining > Duration.ZERO) {
                    val wait = minOf(remaining, retryWaitCap())
                    kaliumLogger.i("$TAG Native push was rejected with app-not-found, next attempt in $wait")
                    delay(wait)
                }
                emit(Unit)
            }
            .first()
    }

    /**
     * A deadline is always written after its backoff. A deadline without a valid backoff therefore comes
     * from an interrupted or broken write and is capped at the first step.
     */
    private suspend fun retryWaitCap(): Duration {
        val backoff = pushTokenRepository.getNativePushRetryBackoff().getOrNull()
        return if (backoff == null || backoff <= Duration.ZERO) {
            INITIAL_APP_NOT_FOUND_BACKOFF
        } else {
            minOf(backoff, MAX_APP_NOT_FOUND_BACKOFF)
        }
    }

    private suspend fun onRegistrationSucceeded(registeredToken: NotificationToken) {
        pushTokenRepository.setUpdateFirebaseTokenFlag(false).onFailure {
            kaliumLogger.e("$TAG Failed to clear the pending registration flag: $it")
        }
        pushTokenRepository.clearNativePushRetryWindow().onFailure {
            kaliumLogger.e("$TAG Failed to clear native push retry window: $it")
        }
        clearPendingWebSocketFallback()
        // A refresh that saved a new token before this check cannot be lost: its own "pending" write may have
        // come before the "false" above, so schedule the new token again.
        if (isTokenReplaced(registeredToken)) {
            kaliumLogger.i("$TAG Notification token changed while the registration finished, scheduling the new one")
            pushTokenRepository.setUpdateFirebaseTokenFlag(true).onFailure {
                kaliumLogger.e("$TAG Failed to schedule registration of the new token: $it")
            }
        }
        turnOffAutoEnabledWebSocket()
        val supported = sessionRepository.isNativePushSupportedByServer(userId).getOrElse { false }
        if (!supported) {
            sessionRepository.setNativePushSupportedByServer(userId, true).onFailure {
                kaliumLogger.e("$TAG Failed to persist native push supported flag: $it")
            }
        }
    }

    private sealed interface AppNotFoundOutcome {
        data object NotAppNotFound : AppNotFoundOutcome
        data object WindowStored : AppNotFoundOutcome
        data object TokenReplaced : AppNotFoundOutcome
        data class WindowNotStored(val backoff: Duration) : AppNotFoundOutcome
    }

    /**
     * Runs non-cancellable: storing the window and checking for a token refresh must not be split, or a
     * refresh could find its window cleared and then overwritten by this rejection of the old token.
     */
    private suspend fun handleAppNotFound(clientId: ClientId, failure: CoreFailure, token: NotificationToken): AppNotFoundOutcome {
        val networkFailure = failure as? NetworkFailure ?: return AppNotFoundOutcome.NotAppNotFound
        if (!networkFailure.isAppNotFoundError()) {
            return AppNotFoundOutcome.NotAppNotFound
        }

        // Enable WebSocket FIRST — ensures the user always has a notification channel
        // even if the process dies before we finish persisting the retry window.
        forceWebSocketFallback()
        // No global isNativePushSupportedByServer = false any more: the rejection is per account
        // (the push bridge decides per user) and is tracked by the per-account retry window.

        val previousBackoff = pushTokenRepository.getNativePushRetryBackoff().getOrElse { null }
        val backoff = nextAppNotFoundBackoff(previousBackoff)
        kaliumLogger.i(
            "$TAG Backend doesn't support native push for client ${clientId.toString().obfuscateId()}, " +
                    "forcing persistent websocket and retrying token registration in $backoff"
        )
        // The update flag stays set, so the pending registration survives restarts and runs once the window passed.
        val stored = pushTokenRepository.setNativePushRetryWindow(clock.now() + backoff, backoff).onFailure {
            kaliumLogger.e(
                "$TAG Failed to persist native push retry window: $it. " +
                        "Retrying in this process after $backoff and on the next app start."
            )
        }.isRight()
        if (isTokenReplaced(token)) {
            // The rejection was for the old token: the new one may try right away.
            pushTokenRepository.allowNativePushRetryNow().onFailure {
                kaliumLogger.e("$TAG Failed to allow an immediate retry for the new token: $it")
            }
            return AppNotFoundOutcome.TokenReplaced
        }
        return if (stored) AppNotFoundOutcome.WindowStored else AppNotFoundOutcome.WindowNotStored(backoff)
    }

    /**
     * Native push works again: the persistent websocket goes off only if this class turned it on and the user
     * has not touched the setting since (the marker is cleared by PersistPersistentWebSocketConnectionStatusUseCase).
     * A websocket the user enabled stays on.
     */
    private suspend fun turnOffAutoEnabledWebSocket() {
        val autoEnabled = pushTokenRepository.isPersistentWebSocketAutoEnabled().getOrElse {
            kaliumLogger.e("$TAG Failed to read whether the websocket was enabled automatically: $it")
            return
        }
        if (!autoEnabled) return
        kaliumLogger.i("$TAG Native push works again, turning off the automatically enabled persistent websocket")
        sessionRepository.updatePersistentWebSocketStatus(userId, false).fold({
            kaliumLogger.e("$TAG Failed to turn off the automatically enabled persistent websocket: $it")
        }, {
            pushTokenRepository.setPersistentWebSocketAutoEnabled(false).onFailure {
                kaliumLogger.e("$TAG Failed to clear the websocket auto-enabled marker: $it")
            }
        })
    }

    private suspend fun forceWebSocketFallback() {
        if (sessionRepository.persistentWebSocketStatus(userId).getOrElse { false }) {
            // Already on, by the user or by an earlier rejection: keep the marker as it is.
            clearPendingWebSocketFallback()
            return
        }
        sessionRepository.updatePersistentWebSocketStatus(userId, true).fold({
            kaliumLogger.e(
                "$TAG Failed to force persistent websocket: $it. " +
                        "Retrying on the next app start or registration run."
            )
            pushTokenRepository.setWebSocketFallbackPending(true).onFailure { failure ->
                kaliumLogger.e("$TAG Failed to remember the pending websocket fallback: $failure")
            }
        }, {
            // Written after enabling: if the process dies in between, the websocket simply stays on.
            pushTokenRepository.setPersistentWebSocketAutoEnabled(true).onFailure { failure ->
                kaliumLogger.e("$TAG Failed to remember that the websocket was enabled automatically: $failure")
            }
            clearPendingWebSocketFallback()
        })
    }

    private suspend fun clearPendingWebSocketFallback() {
        if (pushTokenRepository.isWebSocketFallbackPending().getOrElse { true }) {
            pushTokenRepository.setWebSocketFallbackPending(false).onFailure {
                kaliumLogger.e("$TAG Failed to clear pending websocket fallback: $it")
            }
        }
    }

    private suspend fun retryPendingWebSocketFallback() {
        if (pushTokenRepository.isWebSocketFallbackPending().getOrElse { false }) {
            kaliumLogger.i("$TAG Retrying to force the persistent websocket after an earlier failure")
            withContext(NonCancellable) { forceWebSocketFallback() }
        }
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
