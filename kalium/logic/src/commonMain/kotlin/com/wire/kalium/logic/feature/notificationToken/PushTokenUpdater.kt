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
import com.wire.kalium.common.functional.onSuccess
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
import com.wire.kalium.logic.feature.user.webSocketStatus.blocksAutomaticWebSocket
import com.wire.kalium.logic.feature.user.webSocketStatus.finishWebSocketSetting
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
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.random.Random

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
 * bound by it. If that attempt fails with a transient error (no network, timeout, 5xx), a few short retries
 * ([transientRetryDelay]) follow, then the window starts again with the same backoff. Accounts without an
 * `app-not-found` window keep the old behaviour for other errors: the next start, request or token retries.
 *
 * The websocket fallback records [NativePushState.webSocketAutoEnabled] before it writes the status; if turning it on
 * fails, it is retried a few times with a short backoff before the loop waits for the window.
 *
 * After a successful registration a cleanup (recorded in the same write) turns the persistent websocket off again only
 * if this class turned it on, neither the user nor MDM changed it since, and the registered client and token are still
 * the current ones; then it marks native push as supported. The cleanup is idempotent and resumed at the next start
 * until it finished. Neither the fallback nor the cleanup ever changes a websocket MDM set
 * ([NativePushState.webSocketMdm]), and both first write a user or MDM setting that was recorded but not written yet.
 * A websocket the user turned off ([NativePushState.webSocketUserOff]) is turned on after `app-not-found` as well
 * (Nova E2E, Nr. 12: otherwise nothing arrives) and off again by the cleanup, which restores the user's setting;
 * a websocket that is already on without a marker (e.g. forced by an older version) stays on.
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
    private val tokenSaveLock: Mutex = NotificationTokenSaveLock,
) {

    /**
     * The app forced the websocket on after `app-not-found` while no state could be written, so it is not marked
     * yet: the marker is written once the state can be written again, unless the user or MDM changed the setting
     * since ([NativePushState.webSocketSettingRevision] read at that time). Lost when the process ends.
     */
    private var unmarkedForceRevision: Long? = null

    /**
     * Nova E2E (02.12.2026, Wire-Vergleich Nr. 12): one attempt per start of [monitorTokenChanges] despite a running `app-not-found`
     * window, if the window was stored at least [START_RETRY_MIN_AGE] ago (the server may serve the account by now).
     */
    private var startRetryAvailable = true

    suspend fun monitorTokenChanges() {
        // One start retry per monitoring start (= session start), see [startRetryAvailable].
        startRetryAvailable = true
        withContext(NonCancellable) {
            // A user or MDM setting whose status write failed or was cut off comes first.
            webSocketLock.withLock { finishWebSocketSetting(pushTokenRepository, sessionRepository, userId) }
            finishCleanup()
            retryPendingWebSocketFallback()
            bindLegacyWindowToCurrentRequest()
        }
        combine(
            // Only requests and token saves restart the loop; its own writes do not.
            pushTokenRepository.observeNativePushState().map { it.requestId to it.tokenGeneration },
            // A token saved by this process restarts the loop even if announcing it to this account failed.
            notificationTokenRepository.observeSavedTokenGeneration(),
            clientRepository.observeCurrentClientId(),
        ) { (requestId, _), _, clientId ->
            // Both token signals are mapped to the stored generation: the save of this process and its later
            // announcement to the account are one change and must not cancel and resend the same request.
            Triple(requestId, notificationTokenRepository.getNotificationToken().getOrNull()?.generation, clientId)
        }
            .distinctUntilChanged()
            .collectLatest { (_, _, clientId) -> clientId?.let { registerWhileNeeded(it) } }
    }

    private sealed interface Step {
        data object Done : Step
        data class Wait(val duration: Duration, val retryAfterEpochMs: Long) : Step
        /** [duringWindow]: the start retry, sent while the app-not-found window still runs (Nr. 12). */
        data class Register(val token: NotificationToken, val requestId: Long, val duringWindow: Boolean = false) : Step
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

    /**
     * Nova E2E (Nr. 21, Grok 02.12.): a window stored by an older version has no [NativePushState.retryRequestId].
     * Bind it once to the current request, so it keeps holding now but a later logout/login request lifts it.
     */
    private suspend fun bindLegacyWindowToCurrentRequest() {
        pushTokenRepository.updateNativePushState<Unit> { state ->
            val legacy = state.retryAfterEpochMs != null && state.retryRequestId == null
            NativePushStateTransition(if (legacy) state.copy(retryRequestId = state.requestId) else null, Unit)
        }.onFailure { kaliumLogger.e("$TAG Failed to bind an older retry window to the current request: $it") }
    }

    private suspend fun registerWhileNeeded(clientId: ClientId) {
        // A failed websocket fallback must not wait for the next rejection, which may be days away.
        withContext(NonCancellable) { retryPendingWebSocketFallback() }
        var waitedFor: Long? = null
        // The short fallback retries run once per wait, not again for every decision.
        var fallbackRetried = false
        while (true) {
            when (val step = nextStep(clientId, waitedFor)) {
                Step.Done -> return
                is Step.Wait -> {
                    if (!fallbackRetried) {
                        fallbackRetried = true
                        // It took a while: decide again with the time that is left.
                        if (retryWebSocketFallbackWithBackoff()) continue
                    }
                    kaliumLogger.i("$TAG Native push registration is deferred, next attempt in ${step.duration}")
                    delay(step.duration)
                    // Waited once: a clock that was set back must not keep the window open.
                    waitedFor = step.retryAfterEpochMs
                }

                is Step.Register -> {
                    fallbackRetried = false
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
                // Nova E2E (Nr. 21): an explicit request newer than the window (logout/login) is not bound by it.
                ?.takeIf { (state.retryRequestId ?: state.requestId) == state.requestId }
            if (retryAfter != null && retryAfter != waitedFor) {
                val now = clock.now()
                if (startRetryAvailable) {
                    startRetryAvailable = false
                    val storedAt = state.backoffMs?.let { Instant.fromEpochMilliseconds(retryAfter - it) }
                    if (storedAt != null && now - storedAt >= START_RETRY_MIN_AGE) {
                        kaliumLogger.i("$TAG Retrying the native push registration once at start despite the window")
                        return@updateNativePushState NativePushStateTransition(
                            null,
                            Step.Register(token, state.requestId, duringWindow = true)
                        )
                    }
                }
                val remaining = Instant.fromEpochMilliseconds(retryAfter) - now
                val cap = retryWaitCap(state.backoffMs)
                if (remaining > cap) {
                    // The clock was set back: store the capped end, so a restart does not wait the full cap again.
                    val cappedRetryAfter = (now + cap).toEpochMilliseconds()
                    return@updateNativePushState NativePushStateTransition(
                        state.copy(retryAfterEpochMs = cappedRetryAfter),
                        Step.Wait(cap, cappedRetryAfter)
                    )
                }
                if (remaining > Duration.ZERO) {
                    return@updateNativePushState NativePushStateTransition(null, Step.Wait(remaining, retryAfter))
                }
            }
            NativePushStateTransition(null, Step.Register(token, state.requestId))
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

    private suspend fun applyResult(clientId: ClientId, step: Step.Register, result: Either<CoreFailure, Unit>): Outcome {
        val failure = when (result) {
            is Either.Right -> return applySuccess(clientId, step)
            is Either.Left -> result.value as? NetworkFailure ?: return Outcome.Stop
        }
        return when {
            failure.isAppNotFoundError() -> applyAppNotFound(clientId, step)
            // Grok 02.12.: a transient error of the start retry keeps the running window instead of replacing it
            // with the short retries.
            failure.isTransient() && step.duringWindow -> Outcome.WindowStored
            failure.isTransient() -> applyTransientFailure(clientId, step)
            else -> Outcome.Stop
        }
    }

    private enum class Currency { CURRENT, CLIENT_CHANGED, TOKEN_CHANGED, UNKNOWN }

    /** Read inside a state transition: results and their follow-ups apply only to the current client and token. */
    private suspend fun currency(clientId: String?, generation: Long?): Currency {
        val currentClient = clientRepository.currentClientId().fold({
            if (it is StorageFailure.DataNotFound) return Currency.CLIENT_CHANGED
            kaliumLogger.e("$TAG Failed to read the current client: $it")
            return Currency.UNKNOWN
        }, { it })
        if (currentClient.value != clientId) return Currency.CLIENT_CHANGED
        val currentToken = notificationTokenRepository.getNotificationToken().getOrElse {
            kaliumLogger.e("$TAG Failed to read the current notification token: $it")
            return Currency.UNKNOWN
        }
        return if (currentToken.generation == generation) Currency.CURRENT else Currency.TOKEN_CHANGED
    }

    private suspend fun applySuccess(clientId: ClientId, step: Step.Register): Outcome =
        pushTokenRepository.updateNativePushState<Outcome> { state ->
            when (currency(clientId.value, step.token.generation)) {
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
                    retryAfterEpochMs = null,
                    retryClientId = null,
                    retryGeneration = null,
                    retryRequestId = null,
                    backoffMs = null,
                    transientRetries = 0,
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
     * Stores the window and the pending websocket fallback in one write, then runs the fallback (marker before
     * status). Holds the websocket lock: forcing the websocket and recording that the app did it must not interleave
     * with a change by the user or MDM.
     */
    private suspend fun applyAppNotFound(clientId: ClientId, step: Step.Register): Outcome = webSocketLock.withLock {
        markUnmarkedForce()
        // A user or MDM setting whose status write failed is written first, also when no fallback follows (MDM).
        finishWebSocketSetting(pushTokenRepository, sessionRepository, userId)
        var backoff = INITIAL_APP_NOT_FOUND_BACKOFF
        val outcome = pushTokenRepository.updateNativePushState<Outcome> { state ->
            when (currency(clientId.value, step.token.generation)) {
                Currency.CURRENT -> Unit
                // The new token may be accepted: no window, but keep a notification channel meanwhile.
                Currency.TOKEN_CHANGED -> return@updateNativePushState NativePushStateTransition(
                    state.copy(webSocketFallbackPending = !state.blocksAutomaticWebSocket),
                    Outcome.TokenChanged
                )

                Currency.UNKNOWN -> return@updateNativePushState NativePushStateTransition(
                    state.copy(webSocketFallbackPending = !state.blocksAutomaticWebSocket),
                    Outcome.Stop
                )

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
                state.copy(
                    retryAfterEpochMs = (clock.now() + backoff).toEpochMilliseconds(),
                    retryClientId = clientId.value,
                    retryGeneration = step.token.generation,
                    retryRequestId = step.requestId,
                    backoffMs = backoff.inWholeMilliseconds,
                    transientRetries = 0,
                    // Not against MDM: no fallback is recorded at all then. A user "off" is overridden (Nr. 12).
                    webSocketFallbackPending = !state.blocksAutomaticWebSocket,
                    cleanupPending = false,
                ),
                Outcome.WindowStored
            )
        }.getOrElse {
            kaliumLogger.e(
                "$TAG Failed to persist native push retry window: $it. " +
                        "Retrying in this process after $backoff and on the next app start."
            )
            // Still keep a notification channel: the fallback alone is a smaller write, the marker comes before the
            // status as usual. Only if that fails too is the websocket forced without a marker (marked later).
            val fallbackRecorded = pushTokenRepository.updateNativePushState<Unit> { state ->
                NativePushStateTransition(state.copy(webSocketFallbackPending = !state.blocksAutomaticWebSocket), Unit)
            }
            if (fallbackRecorded.isRight()) runPendingWebSocketFallback() else forceWebSocketWithoutMarker()
            return@withLock Outcome.WindowNotStored(backoff)
        }
        runPendingWebSocketFallback()
        outcome
    }

    /**
     * A transient error right after an expired `app-not-found` window for this client and token: a few short retries
     * with backoff and jitter, then the window starts again with the stored backoff. Without such a window the old
     * behaviour stays (the next start, request or token retries).
     */
    private suspend fun applyTransientFailure(clientId: ClientId, step: Step.Register): Outcome =
        pushTokenRepository.updateNativePushState<Outcome> { state ->
            val afterAppNotFound = state.backoffMs != null &&
                    state.retryClientId == clientId.value && state.retryGeneration == step.token.generation
            if (!afterAppNotFound) return@updateNativePushState NativePushStateTransition(null, Outcome.Stop)
            when (currency(clientId.value, step.token.generation)) {
                Currency.CURRENT -> Unit
                Currency.TOKEN_CHANGED -> return@updateNativePushState NativePushStateTransition(null, Outcome.TokenChanged)
                Currency.CLIENT_CHANGED, Currency.UNKNOWN -> return@updateNativePushState NativePushStateTransition(null, Outcome.Stop)
            }
            val retries = state.transientRetries
            val (wait, nextRetries) = if (retries < MAX_TRANSIENT_RETRIES) {
                transientRetryDelay(retries) to retries + 1
            } else {
                retryWaitCap(state.backoffMs) to 0
            }
            kaliumLogger.i("$TAG Transient error after an app-not-found window, next attempt in $wait")
            NativePushStateTransition(
                state.copy(
                    retryAfterEpochMs = (clock.now() + wait).toEpochMilliseconds(),
                    transientRetries = nextRetries,
                    // Bound to the request that was just sent, or a bypassed window would retry without any wait.
                    retryRequestId = step.requestId,
                ),
                Outcome.WindowStored
            )
        }.getOrElse {
            kaliumLogger.e("$TAG Failed to persist the retry after a transient error, retrying on the next start: $it")
            Outcome.Stop
        }

    /** Must run inside the websocket lock, when no state can be written. Never against a user or MDM setting. */
    private suspend fun forceWebSocketWithoutMarker() {
        val state = pushTokenRepository.getNativePushState().getOrElse {
            kaliumLogger.e("$TAG Failed to read the native push state, the websocket is not forced: $it")
            return
        }
        // Grok 02.12.: without a stored marker the cleanup could not restore the user's "off" later, so a user "off"
        // is only overridden through the marked fallback (retried once the state can be written).
        if (state.blocksAutomaticWebSocket || state.webSocketUserOff || state.webSocketTarget != null) return
        if (sessionRepository.persistentWebSocketStatus(userId).getOrNull() == false) {
            sessionRepository.updatePersistentWebSocketStatus(userId, true).fold({
                kaliumLogger.e("$TAG Failed to force persistent websocket: $it")
            }, {
                unmarkedForceRevision = state.webSocketSettingRevision
            })
        }
    }

    /**
     * Must run inside the websocket lock. Writes the marker for a websocket that [forceWebSocketWithoutMarker] turned
     * on, if it is still on and neither the user nor MDM changed the setting since.
     */
    private suspend fun markUnmarkedForce() {
        val revision = unmarkedForceRevision ?: return
        if (sessionRepository.persistentWebSocketStatus(userId).getOrNull() != true) {
            unmarkedForceRevision = null
            return
        }
        pushTokenRepository.updateNativePushState<Unit> { state ->
            val unchanged = state.webSocketSettingRevision == revision && !state.blocksAutomaticWebSocket &&
                    state.webSocketTarget == null
            NativePushStateTransition(if (unchanged) state.copy(webSocketAutoEnabled = true) else null, Unit)
        }.onSuccess { unmarkedForceRevision = null }
    }

    /**
     * Must run inside the websocket lock. Turns the persistent websocket on while [NativePushState.webSocketFallbackPending]
     * is set. The marker is written before the status, so a crash in between leaves the fallback pending and never an
     * unmarked automatic websocket. An unknown status is never treated as "off": nothing is claimed or changed then.
     * @return `true` if nothing is pending any more
     */
    private suspend fun runPendingWebSocketFallback(): Boolean {
        val state = pushTokenRepository.getNativePushState().getOrElse {
            kaliumLogger.e("$TAG Failed to read the native push state for the websocket fallback: $it")
            return false
        }
        if (!state.webSocketFallbackPending) return true
        // Read before the target below is written and forgotten: a target "off" is the user's choice as well.
        val blocked = state.blocksAutomaticWebSocket
        if (!finishWebSocketSetting(pushTokenRepository, sessionRepository, userId)) return false
        if (blocked) {
            // MDM set the websocket: the app never changes it, not even to keep a channel.
            return pushTokenRepository.updateNativePushState<Unit> { current ->
                NativePushStateTransition(current.copy(webSocketFallbackPending = false), Unit)
            }.isRight()
        }
        val enabled = sessionRepository.persistentWebSocketStatus(userId).getOrElse {
            kaliumLogger.e("$TAG Failed to read the persistent websocket status: $it. Retrying the fallback later.")
            return false
        }
        if (!enabled) {
            // Already on (by the user, MDM or an earlier rejection) keeps the marker as it is; only "off" is claimed.
            val stillPending = pushTokenRepository.updateNativePushState<Boolean> { current ->
                if (current.webSocketFallbackPending && !current.blocksAutomaticWebSocket && current.webSocketTarget == null) {
                    NativePushStateTransition(current.copy(webSocketAutoEnabled = true), true)
                } else {
                    NativePushStateTransition(null, false)
                }
            }.getOrElse {
                kaliumLogger.e("$TAG Failed to record the automatic websocket: $it. Retrying the fallback later.")
                return false
            }
            if (!stillPending) return true
            val written = sessionRepository.updatePersistentWebSocketStatus(userId, true)
            if (written is Either.Left) {
                kaliumLogger.e("$TAG Failed to force persistent websocket: ${written.value}. Retrying the fallback later.")
                return false
            }
        }
        return pushTokenRepository.updateNativePushState<Unit> { current ->
            NativePushStateTransition(current.copy(webSocketFallbackPending = false), Unit)
        }.onFailure { kaliumLogger.e("$TAG Failed to finish the websocket fallback: $it") }.isRight()
    }

    private suspend fun retryPendingWebSocketFallback(): Boolean {
        if (pushTokenRepository.getNativePushState().getOrNull()?.webSocketFallbackPending != true) return true
        kaliumLogger.i("$TAG Turning on the persistent websocket after app-not-found")
        return webSocketLock.withLock { runPendingWebSocketFallback() }
    }

    /**
     * A few short retries of a failed fallback, so the account does not stay without any channel until the window ends.
     * @return `true` if a fallback was pending (and time passed)
     */
    private suspend fun retryWebSocketFallbackWithBackoff(): Boolean {
        if (pushTokenRepository.getNativePushState().getOrNull()?.webSocketFallbackPending != true) return false
        var wait = FALLBACK_RETRY_INITIAL_DELAY
        repeat(FALLBACK_RETRY_ATTEMPTS) {
            delay(wait)
            if (withContext(NonCancellable) { retryPendingWebSocketFallback() }) return true
            wait *= 2
        }
        kaliumLogger.e("$TAG The websocket fallback still fails, retrying on the next start or rejection")
        return true
    }

    /**
     * Follow-up of a successful registration, idempotent and resumed at the next start while [NativePushState.cleanupPending]
     * is set: the persistent websocket goes off only if this class turned it on, neither the user nor MDM changed it
     * since (both clear the marker inside the websocket lock), MDM did not set it, and the registered client and token
     * are still current (checked before and after the status read; the token save lock is held, a client change during
     * the write turns the websocket on again); then native push is marked as supported again.
     */
    private suspend fun finishCleanup() {
        if (pushTokenRepository.getNativePushState().getOrNull()?.cleanupPending != true) return
        webSocketLock.withLock {
            markUnmarkedForce()
            // A user or MDM setting is written first; the cleanup waits for it.
            if (!finishWebSocketSetting(pushTokenRepository, sessionRepository, userId)) return@withLock
            // The token cannot change while the websocket goes off for the registered one.
            tokenSaveLock.withLock { pushTokenRepository.updateNativePushState<Unit> { state -> cleanupTransition(state) } }
                .onFailure { kaliumLogger.e("$TAG Failed to finish the native push cleanup, retrying on the next start: $it") }
        }
    }

    private suspend fun cleanupTransition(state: NativePushState): NativePushStateTransition<Unit> {
        if (!state.cleanupPending) return NativePushStateTransition(null, Unit)
        val currencyBefore = currency(state.registeredClientId, state.registeredGeneration)
        if (currencyBefore != Currency.CURRENT) return cleanupForChangedIdentity(state, currencyBefore)
        // MDM set the websocket: never turned off by the app.
        var autoEnabled = state.webSocketAutoEnabled && state.webSocketMdm == null
        var finished = true
        if (autoEnabled) {
            val enabled = sessionRepository.persistentWebSocketStatus(userId).getOrElse {
                kaliumLogger.e("$TAG Failed to read the persistent websocket status: $it. Retrying the cleanup later.")
                return NativePushStateTransition(null, Unit)
            }
            // The client may have changed while the status was read (the token cannot, see finishCleanup).
            val currencyAfter = currency(state.registeredClientId, state.registeredGeneration)
            if (currencyAfter != Currency.CURRENT) return cleanupForChangedIdentity(state, currencyAfter)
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
                if (!autoEnabled && currency(state.registeredClientId, state.registeredGeneration) == Currency.CLIENT_CHANGED) {
                    // Changed during the write itself: the new client has not registered yet, keep its channel.
                    kaliumLogger.i("$TAG The client changed while the websocket went off, turning it on again")
                    if (sessionRepository.updatePersistentWebSocketStatus(userId, true).isRight()) {
                        return NativePushStateTransition(state.copy(cleanupPending = false), Unit)
                    }
                    // Not on again: leave a pending fallback (the new client's loop runs it), never a finished cleanup
                    // that dropped the channel and the marker.
                    kaliumLogger.e("$TAG Failed to turn the websocket on again for the new client, retrying the fallback")
                    return NativePushStateTransition(
                        state.copy(
                            webSocketAutoEnabled = false,
                            webSocketFallbackPending = !state.blocksAutomaticWebSocket,
                            cleanupPending = false,
                        ),
                        Unit
                    )
                }
            }
        }
        if (finished && !markNativePushSupported()) finished = false
        return NativePushStateTransition(state.copy(webSocketAutoEnabled = autoEnabled, cleanupPending = !finished), Unit)
    }

    private fun cleanupForChangedIdentity(state: NativePushState, currency: Currency): NativePushStateTransition<Unit> =
        if (currency == Currency.UNKNOWN) {
            // Retried on the next start or success.
            NativePushStateTransition(null, Unit)
        } else {
            kaliumLogger.i("$TAG Client or token changed since the registration, the websocket stays as it is")
            // The next success records its own cleanup.
            NativePushStateTransition(state.copy(cleanupPending = false), Unit)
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

    /** No network, timeouts (mapped to NoNetworkConnection) and 5xx. */
    private fun NetworkFailure.isTransient(): Boolean = when (this) {
        is NetworkFailure.NoNetworkConnection -> true
        is NetworkFailure.ServerMiscommunication -> when (val exception = kaliumException) {
            is KaliumException.ServerError -> true
            is KaliumException.InvalidRequestError -> exception.errorResponse.code in SERVER_ERROR_CODES
            else -> false
        }

        else -> false
    }

    companion object {
        private const val TAG = "PushTokenUpdater"
        private const val APP_NOT_FOUND_CODE = 404
        private const val APP_NOT_FOUND_LABEL = "app-not-found"
        private val SERVER_ERROR_CODES = 500..599
        // Nova E2E (02.12.2026, Nr. 12): was 1 day doubling to 7 days; with the websocket forced the retry is cheap.
        internal val INITIAL_APP_NOT_FOUND_BACKOFF: Duration = 15.minutes
        internal val MAX_APP_NOT_FOUND_BACKOFF: Duration = 6.hours
        internal val START_RETRY_MIN_AGE: Duration = 15.minutes
        internal const val MAX_TRANSIENT_RETRIES = 5
        internal val INITIAL_TRANSIENT_RETRY_DELAY: Duration = 1.minutes
        internal const val FALLBACK_RETRY_ATTEMPTS = 5
        internal val FALLBACK_RETRY_INITIAL_DELAY: Duration = 30.seconds

        internal fun nextAppNotFoundBackoff(previous: Duration?): Duration =
            if (previous == null || previous <= Duration.ZERO) {
                INITIAL_APP_NOT_FOUND_BACKOFF
            } else {
                minOf(previous * 2, MAX_APP_NOT_FOUND_BACKOFF)
            }

        /** 1, 2, 4, 8, 16 minutes for retries 0..4, each plus up to 20 % jitter. */
        internal fun transientRetryDelay(retries: Int, random: Random = Random.Default): Duration {
            val base = INITIAL_TRANSIENT_RETRY_DELAY * (1 shl retries.coerceIn(0, MAX_TRANSIENT_RETRIES - 1))
            return base + (base.inWholeMilliseconds * random.nextDouble(0.0, MAX_JITTER)).milliseconds
        }

        private const val MAX_JITTER = 0.2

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
