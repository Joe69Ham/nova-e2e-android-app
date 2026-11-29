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
import com.wire.kalium.common.error.StorageFailure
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
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.user.webSocketStatus.PersistentWebSocketStatusLock
import com.wire.kalium.network.exceptions.KaliumException
import com.wire.kalium.util.DelicateKaliumApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * Registers the native push token for the current client.
 *
 * All state lives in one [NativePushState] record per account and changes only through
 * [PushTokenRepository.updateNativePushState]. A registration is needed while the record has an explicit request
 * or while the token generation and client registered last differ from the current ones (this also catches accounts
 * a token save could not reach).
 *
 * One sequential loop per client decides, sends the request and applies its result; the next attempt starts only
 * after the result was applied. A result is applied only if the client and the token generation it was sent for are
 * still current when it is written.
 *
 * When the backend answers `404 app-not-found` (e.g. the push bridge does not serve this account yet), the persistent
 * websocket is forced on and a retry window for this client and token generation is stored instead of disabling
 * native push forever. The window starts at [INITIAL_APP_NOT_FOUND_BACKOFF], doubles on every new rejection and is
 * capped at [MAX_APP_NOT_FOUND_BACKOFF]. Exactly one attempt is made once it has passed; a new token or client is not
 * bound by it. After a successful registration a cleanup (recorded in the same write) turns the persistent websocket
 * off again only if this class turned it on and neither the user nor MDM changed it since, and marks native push as
 * supported. The cleanup is idempotent and resumed at the next start until it finished.
 */
@OptIn(DelicateKaliumApi::class)
internal class PushTokenUpdater(
    private val clientRepository: ClientRepository,
    private val notificationTokenRepository: NotificationTokenRepository,
    private val pushTokenRepository: PushTokenRepository,
    private val sessionRepository: SessionRepository,
    private val userId: UserId,
    private val clock: Clock = Clock.System,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) {

    suspend fun monitorTokenChanges() {
        withContext(NonCancellable) {
            finishCleanup()
            retryPendingWebSocketFallback()
        }
        combine(
            // Only requests and token saves restart the loop; its own writes do not.
            pushTokenRepository.observeNativePushState().map { it.requestId to it.tokenGeneration },
            clientRepository.observeCurrentClientId(),
        ) { trigger, clientId -> trigger to clientId }
            .distinctUntilChanged()
            .collectLatest { (_, clientId) -> clientId?.let { registerWhileNeeded(it) } }
    }

    private sealed interface Step {
        data object Done : Step
        data class Wait(val duration: Duration, val retryAfterEpochMs: Long) : Step
        data class Register(val token: NotificationToken, val requestId: Long) : Step
    }

    private sealed interface Outcome {
        /** Applied; the loop decides again (usually: nothing left to do). */
        data object Registered : Outcome
        data object WindowStored : Outcome
        data class WindowNotStored(val backoff: Duration) : Outcome

        /** The token changed while the request ran: the loop decides again for the new one. */
        data object TokenChanged : Outcome

        /** Another client, an unknown state or an error retried on the next start, request or token save. */
        data object Stop : Outcome
    }

    private suspend fun registerWhileNeeded(clientId: ClientId) {
        // A failed websocket fallback must not wait for the next rejection, which may be days away.
        withContext(NonCancellable) { retryPendingWebSocketFallback() }
        var waitedFor: Long? = null
        while (true) {
            when (val step = nextStep(clientId, waitedFor)) {
                Step.Done -> return
                is Step.Wait -> {
                    kaliumLogger.i("$TAG Native push was rejected with app-not-found, next attempt in ${step.duration}")
                    delay(step.duration)
                    // Waited once: a clock that was set back must not keep the window open.
                    waitedFor = step.retryAfterEpochMs
                }

                is Step.Register -> {
                    val result = registerToken(clientId, step.token)
                    when (val outcome = withContext(NonCancellable) { applyResult(clientId, step, result) }) {
                        Outcome.Registered -> {
                            kaliumLogger.i("$TAG Firebase token registered successfully")
                            withContext(NonCancellable) { finishCleanup() }
                        }

                        Outcome.TokenChanged ->
                            kaliumLogger.i("$TAG Notification token changed during registration, registering the new one")

                        Outcome.WindowStored -> Unit
                        // Keep the load bounded in this process even though the window could not be persisted.
                        is Outcome.WindowNotStored -> delay(outcome.backoff)
                        Outcome.Stop -> return
                    }
                }
            }
        }
    }

    private suspend fun nextStep(clientId: ClientId, waitedFor: Long?): Step =
        pushTokenRepository.updateNativePushState<Step> { state ->
            val token = notificationTokenRepository.getNotificationToken().getOrElse {
                kaliumLogger.i("$TAG No notification token to register yet: $it")
                return@updateNativePushState NativePushStateTransition(null, Step.Done)
            }
            if (!state.needsRegistration(clientId, token.generation)) {
                return@updateNativePushState NativePushStateTransition(null, Step.Done)
            }
            val retryAfter = state.retryAfterEpochMs
                ?.takeIf { state.retryClientId == clientId.value && state.retryGeneration == token.generation }
            if (retryAfter != null && retryAfter != waitedFor) {
                val remaining = Instant.fromEpochMilliseconds(retryAfter) - clock.now()
                if (remaining > Duration.ZERO) {
                    val wait = minOf(remaining, retryWaitCap(state.backoffMs))
                    return@updateNativePushState NativePushStateTransition(null, Step.Wait(wait, retryAfter))
                }
            }
            NativePushStateTransition(
                state.copy(attemptClientId = clientId.value, attemptGeneration = token.generation),
                Step.Register(token, state.requestId)
            )
        }.getOrElse {
            kaliumLogger.e("$TAG Failed to read or update the native push state, retrying on the next start: $it")
            Step.Done
        }

    private fun NativePushState.needsRegistration(clientId: ClientId, generation: Long): Boolean =
        pending || registeredClientId != clientId.value || registeredGeneration != generation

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

    private suspend fun applyResult(clientId: ClientId, step: Step.Register, result: Either<CoreFailure, Unit>): Outcome =
        when (result) {
            is Either.Right -> applySuccess(clientId, step)
            is Either.Left -> if ((result.value as? NetworkFailure)?.isAppNotFoundError() == true) {
                applyAppNotFound(clientId, step)
            } else {
                Outcome.Stop
            }
        }

    private enum class Currency { CURRENT, CLIENT_CHANGED, TOKEN_CHANGED, UNKNOWN }

    /** Read inside the state transition: the result of a request may only be written for the current client and token. */
    private suspend fun currency(clientId: ClientId, sent: NotificationToken): Currency {
        val currentClient = clientRepository.currentClientId().fold({
            if (it is StorageFailure.DataNotFound) return Currency.CLIENT_CHANGED
            kaliumLogger.e("$TAG Failed to read the current client: $it")
            return Currency.UNKNOWN
        }, { it })
        if (currentClient != clientId) return Currency.CLIENT_CHANGED
        val currentToken = notificationTokenRepository.getNotificationToken().getOrElse {
            kaliumLogger.e("$TAG Failed to read the current notification token: $it")
            return Currency.UNKNOWN
        }
        return if (currentToken.generation == sent.generation) Currency.CURRENT else Currency.TOKEN_CHANGED
    }

    private suspend fun applySuccess(clientId: ClientId, step: Step.Register): Outcome =
        pushTokenRepository.updateNativePushState<Outcome> { state ->
            when (currency(clientId, step.token)) {
                Currency.CURRENT -> Unit
                Currency.TOKEN_CHANGED -> return@updateNativePushState NativePushStateTransition(null, Outcome.TokenChanged)
                Currency.CLIENT_CHANGED, Currency.UNKNOWN -> return@updateNativePushState NativePushStateTransition(null, Outcome.Stop)
            }
            NativePushStateTransition(
                state.copy(
                    // A request that came in while this one ran still needs its own registration.
                    pending = state.pending && state.requestId != step.requestId,
                    registeredClientId = clientId.value,
                    registeredGeneration = step.token.generation,
                    attemptClientId = null,
                    attemptGeneration = null,
                    retryAfterEpochMs = null,
                    retryClientId = null,
                    retryGeneration = null,
                    backoffMs = null,
                    webSocketFallbackPending = false,
                    cleanupPending = true,
                ),
                Outcome.Registered
            )
        }.getOrElse {
            kaliumLogger.e("$TAG Failed to persist the successful registration, retrying on the next start: $it")
            Outcome.Stop
        }

    /**
     * Holds the websocket lock: forcing the websocket and recording that the app did it must not interleave with a
     * change by the user or MDM.
     */
    private suspend fun applyAppNotFound(clientId: ClientId, step: Step.Register): Outcome = webSocketLock.withLock {
        var transitionRan = false
        var backoff = INITIAL_APP_NOT_FOUND_BACKOFF
        pushTokenRepository.updateNativePushState<Outcome> { state ->
            transitionRan = true
            when (currency(clientId, step.token)) {
                Currency.CURRENT -> Unit
                // The new token may be accepted: no window, but keep a notification channel meanwhile.
                Currency.TOKEN_CHANGED -> return@updateNativePushState NativePushStateTransition(
                    forceWebSocket(state),
                    Outcome.TokenChanged
                )

                Currency.UNKNOWN -> return@updateNativePushState NativePushStateTransition(forceWebSocket(state), Outcome.Stop)
                Currency.CLIENT_CHANGED -> return@updateNativePushState NativePushStateTransition(null, Outcome.Stop)
            }
            backoff = nextAppNotFoundBackoff(state.backoffMs?.milliseconds)
            kaliumLogger.i(
                "$TAG Backend doesn't support native push for client ${clientId.toString().obfuscateId()}, " +
                        "forcing persistent websocket and retrying token registration in $backoff"
            )
            // No global isNativePushSupportedByServer = false any more: the rejection is per account
            // (the push bridge decides per user) and is tracked by the per-account retry window.
            NativePushStateTransition(
                forceWebSocket(state).copy(
                    retryAfterEpochMs = (clock.now() + backoff).toEpochMilliseconds(),
                    retryClientId = clientId.value,
                    retryGeneration = step.token.generation,
                    backoffMs = backoff.inWholeMilliseconds,
                    attemptClientId = null,
                    attemptGeneration = null,
                    cleanupPending = false,
                ),
                Outcome.WindowStored
            )
        }.getOrElse {
            kaliumLogger.e(
                "$TAG Failed to persist native push retry window: $it. " +
                        "Retrying in this process after $backoff and on the next app start."
            )
            // Unreadable state: still keep a notification channel. Without a marker it is never turned off automatically.
            if (!transitionRan) forceWebSocketWithoutMarker()
            Outcome.WindowNotStored(backoff)
        }
    }

    /**
     * Must run inside the websocket lock. An unknown status is never treated as "off": the app then neither claims the
     * websocket nor changes it, and retries later.
     */
    private suspend fun forceWebSocket(state: NativePushState): NativePushState =
        sessionRepository.persistentWebSocketStatus(userId).fold({
            kaliumLogger.e("$TAG Failed to read the persistent websocket status: $it. Retrying the fallback later.")
            state.copy(webSocketFallbackPending = true)
        }, { enabled ->
            if (enabled) {
                // Already on, by the user, MDM or an earlier rejection: keep the marker as it is.
                state.copy(webSocketFallbackPending = false)
            } else {
                sessionRepository.updatePersistentWebSocketStatus(userId, true).fold({
                    kaliumLogger.e("$TAG Failed to force persistent websocket: $it. Retrying on the next app start or run.")
                    state.copy(webSocketFallbackPending = true)
                }, {
                    state.copy(webSocketAutoEnabled = true, webSocketFallbackPending = false)
                })
            }
        })

    private suspend fun forceWebSocketWithoutMarker() {
        if (sessionRepository.persistentWebSocketStatus(userId).getOrNull() == false) {
            sessionRepository.updatePersistentWebSocketStatus(userId, true).onFailure {
                kaliumLogger.e("$TAG Failed to force persistent websocket: $it")
            }
        }
    }

    private suspend fun retryPendingWebSocketFallback() {
        if (pushTokenRepository.getNativePushState().getOrNull()?.webSocketFallbackPending != true) return
        kaliumLogger.i("$TAG Retrying to force the persistent websocket after an earlier failure")
        webSocketLock.withLock {
            pushTokenRepository.updateNativePushState<Unit> { state ->
                NativePushStateTransition(if (state.webSocketFallbackPending) forceWebSocket(state) else null, Unit)
            }
        }.onFailure { kaliumLogger.e("$TAG Failed to retry the websocket fallback: $it") }
    }

    /**
     * Follow-up of a successful registration, idempotent and resumed at the next start while [NativePushState.cleanupPending]
     * is set: the persistent websocket goes off only if this class turned it on and neither the user nor MDM changed it
     * since (both clear the marker inside the websocket lock); then native push is marked as supported again.
     */
    private suspend fun finishCleanup() {
        if (pushTokenRepository.getNativePushState().getOrNull()?.cleanupPending != true) return
        webSocketLock.withLock {
            pushTokenRepository.updateNativePushState<Unit> { state ->
                if (!state.cleanupPending) return@updateNativePushState NativePushStateTransition(null, Unit)
                var autoEnabled = state.webSocketAutoEnabled
                var finished = true
                if (autoEnabled) {
                    sessionRepository.persistentWebSocketStatus(userId).fold({
                        kaliumLogger.e("$TAG Failed to read the persistent websocket status: $it. Retrying the cleanup later.")
                        finished = false
                    }, { enabled ->
                        if (!enabled) {
                            autoEnabled = false
                        } else {
                            kaliumLogger.i("$TAG Native push works again, turning off the automatically enabled persistent websocket")
                            sessionRepository.updatePersistentWebSocketStatus(userId, false).fold({
                                kaliumLogger.e("$TAG Failed to turn off the automatically enabled persistent websocket: $it")
                                finished = false
                            }, {
                                autoEnabled = false
                            })
                        }
                    })
                }
                if (finished && !markNativePushSupported()) finished = false
                NativePushStateTransition(state.copy(webSocketAutoEnabled = autoEnabled, cleanupPending = !finished), Unit)
            }
        }.onFailure { kaliumLogger.e("$TAG Failed to finish the native push cleanup, retrying on the next start: $it") }
    }

    private suspend fun markNativePushSupported(): Boolean {
        if (sessionRepository.isNativePushSupportedByServer(userId).getOrElse { false }) return true
        return sessionRepository.setNativePushSupportedByServer(userId, true).onFailure {
            kaliumLogger.e("$TAG Failed to persist native push supported flag: $it")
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

        /**
         * The remaining wait is capped by the stored backoff (at most [MAX_APP_NOT_FOUND_BACKOFF]), so a clock that was
         * set back or a broken stored value cannot block the registration for longer. A window without a valid backoff
         * is capped at the first step.
         */
        internal fun retryWaitCap(backoffMs: Long?): Duration =
            if (backoffMs == null || backoffMs <= 0) {
                INITIAL_APP_NOT_FOUND_BACKOFF
            } else {
                minOf(backoffMs.milliseconds, MAX_APP_NOT_FOUND_BACKOFF)
            }
    }
}
