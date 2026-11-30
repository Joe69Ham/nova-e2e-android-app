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

import com.wire.kalium.common.error.NetworkFailure
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.configuration.notification.SavedNotificationToken
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.client.ClientRepository
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.notification.FakeMetadataDAO
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenDataSource
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_STATE_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.SHOULD_UPDATE_FIREBASE_TOKEN_KEY
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.AccountBusyException
import com.wire.kalium.logic.feature.UserSessionScope
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.FALLBACK_RETRY_INITIAL_DELAY
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.INITIAL_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.MAX_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.nextAppNotFoundBackoff
import com.wire.kalium.logic.feature.user.ObserveValidAccountsUseCase
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultResult
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultUseCaseImpl
import com.wire.kalium.logic.feature.user.webSocketStatus.PersistPersistentWebSocketConnectionStatusUseCaseImpl
import com.wire.kalium.logic.feature.user.webSocketStatus.SetAllPersistentWebSocketEnabledResult
import com.wire.kalium.logic.feature.user.webSocketStatus.SetPersistentWebSocketForAllUsersUseCaseImpl
import com.wire.kalium.logic.framework.TestUser
import com.wire.kalium.logic.test_util.serverMiscommunicationFailure
import com.wire.kalium.network.api.model.GenericAPIErrorResponse
import com.wire.kalium.network.exceptions.KaliumException
import com.wire.kalium.util.DelicateKaliumApi
import dev.mokkery.MockMode
import dev.mokkery.answering.calls
import dev.mokkery.answering.returns
import dev.mokkery.answering.throws
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class, DelicateKaliumApi::class)
class PushTokenUpdaterTest {

    // ---- Basics ------------------------------------------------------------------------------------------------

    @Test
    fun givenTheCurrentClientAndTokenAreRegistered_thenNothingHappens() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        assertEquals(0, arrangement.registerCalls)
    }

    @Test
    fun givenANewAccount_thenTheTokenIsRegisteredOnceAndRecorded() = runTest {
        val arrangement = Arrangement(this)
        arrangement.start()
        assertEquals(listOf(CLIENT_A to MOCK_TOKEN), arrangement.registered)
        val state = arrangement.state()
        assertFalse(state.pending)
        assertEquals(CLIENT_A, state.registeredClientId)
        assertEquals(arrangement.firstGeneration, state.registeredGeneration)
        assertFalse(state.cleanupPending)

        arrangement.restart()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenNoClientYet_thenNothingHappensUntilTheClientIsRegistered() = runTest {
        val arrangement = Arrangement(this).withClient(null)
        arrangement.start()
        assertEquals(0, arrangement.registerCalls)

        arrangement.withClient(CLIENT_A)
        runCurrent()
        assertEquals(listOf(CLIENT_A to MOCK_TOKEN), arrangement.registered)
    }

    @Test
    fun givenNoTokenYet_whenTheFirstTokenIsSaved_thenItIsRegistered() = runTest {
        val arrangement = Arrangement(this, initialToken = null)
        arrangement.start()
        assertEquals(0, arrangement.registerCalls)

        arrangement.saveToken(NEW_TOKEN)
        runCurrent()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
    }

    @Test
    fun apnsTransportsAreSentWithTheExactTokenClientAndApplication() = runTest {
        for (transport in listOf("APNS", "APNS_SANDBOX")) {
            val arrangement = Arrangement(this, initialToken = null)
            arrangement.tokens.persistNotificationToken("00abff", transport, "com.wire.prism.ios")
            arrangement.start()
            assertEquals(listOf(listOf("com.wire.prism.ios", CLIENT_A, "00abff", transport)), arrangement.requests)
            arrangement.stop()
        }
    }

    @Test
    fun givenAnExplicitRequest_thenTheSameClientAndTokenAreRegisteredAgain() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        // What LogoutUseCase does on a soft logout.
        arrangement.pushTokens.setUpdateFirebaseTokenFlag(true)
        runCurrent()
        assertEquals(listOf(CLIENT_A to MOCK_TOKEN), arrangement.registered)
        assertFalse(arrangement.state().pending)
    }

    @Test
    fun givenAnotherClient_thenItIsRegisteredEvenWithoutARequest() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        arrangement.withClient(CLIENT_B)
        runCurrent()
        assertEquals(listOf(CLIENT_B to MOCK_TOKEN), arrangement.registered)
        assertEquals(CLIENT_B, arrangement.state().registeredClientId)
    }

    @Test
    fun givenOtherErrors_thenNoRetryWindowAndNoWebSocketChange() = runTest {
        val failures = listOf(
            serverMiscommunicationFailure(code = 404, label = "not-found"),
            serverMiscommunicationFailure(code = 403, label = "forbidden"),
            serverMiscommunicationFailure(code = 500, label = "app-not-found"),
            serverMiscommunicationFailure(code = 503, label = "unavailable"),
            NO_NETWORK.value,
            SERVER_ERROR.value,
        )
        for (failure in failures) {
            val arrangement = Arrangement(this).withResults(Either.Left(failure))
            arrangement.start()
            assertEquals(1, arrangement.registerCalls)
            assertNull(arrangement.state().retryAfterEpochMs)
            assertNull(arrangement.state().backoffMs)
            assertEquals(emptyList(), arrangement.webSocketWrites)
            arrangement.stop()
        }
    }

    @Test
    fun failedRegistrationIsRetriedWhenMonitoringRestarts() = runTest {
        val arrangement = Arrangement(this).withResults(Either.Left(serverMiscommunicationFailure(code = 503, label = "unavailable")))
        arrangement.start()
        assertTrue(arrangement.state().pending)
        arrangement.restart()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.state().pending)
    }

    // ---- Migration from the integration state --------------------------------------------------------------------

    @Test
    fun givenTheOlderPermanentOptOut_thenTheAccountRegistersOnceAndMarksNativePushSupported() = runTest {
        val server = ServerRow(supported = false)
        val arrangement = Arrangement(this, server = server)
        arrangement.dao.values.value = mapOf(SHOULD_UPDATE_FIREBASE_TOKEN_KEY to "false")
        arrangement.start()
        assertEquals(1, arrangement.registerCalls)
        assertTrue(server.supported)

        arrangement.restart()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun twoOlderAccountsSharingOneServerRowBothRecoverInEitherStartOrder() = runTest {
        for (firstStarts in listOf(0, 1)) {
            val server = ServerRow(supported = false)
            val accounts = listOf(
                Arrangement(this, server = server, userId = UserId("first", "wire.com")),
                Arrangement(this, server = server, userId = UserId("second", "wire.com")),
            )
            accounts.forEach { it.dao.values.value = mapOf(SHOULD_UPDATE_FIREBASE_TOKEN_KEY to "false") }
            accounts[firstStarts].start()
            accounts[1 - firstStarts].start()
            accounts.forEach { assertEquals(1, it.registerCalls) }
            accounts.forEach { it.stop() }
        }
    }

    // ---- app-not-found window ------------------------------------------------------------------------------------

    @Test
    fun givenAppNotFound_thenTheWindowAndTheMarkerAreWrittenBeforeTheWebSocketGoesOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()

        val state = arrangement.state()
        assertEquals((arrangement.now() + INITIAL_APP_NOT_FOUND_BACKOFF).toEpochMilliseconds(), state.retryAfterEpochMs)
        assertEquals(CLIENT_A, state.retryClientId)
        assertEquals(arrangement.firstGeneration, state.retryGeneration)
        assertTrue(state.webSocketAutoEnabled)
        assertTrue(arrangement.webSocketOn)
        assertTrue(state.pending)
        assertFalse(state.webSocketFallbackPending)
        // Window (with the pending fallback), then the marker, then the websocket, then the fallback is done:
        // a crash at any point leaves either a pending fallback or a marked websocket.
        assertEquals(listOf("state", "state", "websocket", "state"), arrangement.events.takeLast(4))
    }

    @Test
    fun givenRepeatedAppNotFound_thenOneAttemptPerWindowAndTheBackoffGrows() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND, APP_NOT_FOUND, APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        val windows = listOf(1.days, 2.days, 4.days, 7.days, 7.days)
        windows.forEachIndexed { index, window ->
            assertEquals(index + 1, arrangement.registerCalls)
            assertEquals(window.inWholeMilliseconds, arrangement.state().backoffMs)
            advanceTimeBy(window - 1.milliseconds)
            runCurrent()
            assertEquals(index + 1, arrangement.registerCalls)
            advanceTimeBy(1.milliseconds)
            runCurrent()
        }
        // The default result succeeds: the window is forgotten.
        assertEquals(6, arrangement.registerCalls)
        assertNull(arrangement.state().backoffMs)
        assertNull(arrangement.state().retryAfterEpochMs)
    }

    @Test
    fun backoffStartsAtOneDayDoublesAndIsCappedAtSevenDays() {
        assertEquals(1.days, nextAppNotFoundBackoff(null))
        assertEquals(1.days, nextAppNotFoundBackoff(Duration.ZERO))
        assertEquals(2.days, nextAppNotFoundBackoff(1.days))
        assertEquals(4.days, nextAppNotFoundBackoff(2.days))
        assertEquals(7.days, nextAppNotFoundBackoff(4.days))
        assertEquals(7.days, nextAppNotFoundBackoff(7.days))
    }

    @Test
    fun givenAPendingWindowAtStart_thenNoAttemptBeforeItEndsAndExactlyOneAfter() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 2.days, backoff = 2.days)
        arrangement.start()
        advanceTimeBy(2.days - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenAnExpiredWindowAtStart_thenOneAttemptRightAway() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = (-1).days, backoff = 1.days)
        arrangement.start()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenTheClockWasSetBack_thenTheWaitIsCappedByTheStoredBackoff() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 300.days, backoff = 2.days)
        arrangement.start()
        advanceTimeBy(2.days - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenAWindowWithoutBackoff_thenTheWaitIsCappedAtTheFirstStep() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 300.days, backoff = null)
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        assertEquals(MAX_APP_NOT_FOUND_BACKOFF, nextAppNotFoundBackoff(MAX_APP_NOT_FOUND_BACKOFF))
    }

    @Test
    fun givenAWindowOfAnotherClient_thenTheNewClientIsNotBoundByIt() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 5.days, backoff = 4.days)
        arrangement.withClient(CLIENT_B)
        arrangement.start()
        assertEquals(listOf(CLIENT_B to MOCK_TOKEN), arrangement.registered)
    }

    @Test
    fun givenTheClientIsRemovedDuringTheWait_thenTheRetryIsCancelled() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 1.days, backoff = 1.days)
        arrangement.start()
        arrangement.withClient(null)
        runCurrent()
        advanceTimeBy(2.days)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
    }

    @Test
    fun givenTheWindowCannotBeStored_thenTheProcessStillWaitsOneBackoffBeforeTheNextAttempt() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.dao.failWrite = { key, value -> key == NATIVE_PUSH_STATE_KEY && value != null && decode(value).retryAfterEpochMs != null }
        arrangement.start()
        assertEquals(1, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - 1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
    }

    @Test
    fun givenTheStateCannotBeRead_thenNothingIsSentAndNothingLoops() = runTest {
        val arrangement = Arrangement(this)
        arrangement.dao.failingReads += NATIVE_PUSH_STATE_KEY
        arrangement.start()
        advanceTimeBy(10.days)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
    }

    // ---- Overlaps (barriers) -------------------------------------------------------------------------------------

    @Test
    fun givenTheClientChangesWithTheSameTokenBetweenTheRequestAndItsResult_thenTheNewClientIsRegistered() = runTest {
        val arrangement = Arrangement(this)
        val barrier = Barrier().also { arrangement.clientReadBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        arrangement.withClient(CLIENT_B)
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_B to MOCK_TOKEN), arrangement.registered)
        val state = arrangement.state()
        assertEquals(CLIENT_B, state.registeredClientId)
        assertFalse(state.pending)
    }

    @Test
    fun givenAppNotFoundForTheOldClient_whenTheClientChangedMeanwhile_thenNoWindowBlocksTheNewClient() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        val barrier = Barrier().also { arrangement.clientReadBarrier = it }
        arrangement.start()
        arrangement.withClient(CLIENT_B)
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_B to MOCK_TOKEN), arrangement.registered)
        assertNull(arrangement.state().retryAfterEpochMs)
    }

    @Test
    fun givenANewTokenIsSavedWhileTheWindowIsWritten_thenTheNewTokenIsRegisteredRightAway() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        val barrier = arrangement.blockStateWrite { it.retryAfterEpochMs != null }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        launch { arrangement.saveToken(NEW_TOKEN) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_A to NEW_TOKEN), arrangement.registered)
        val state = arrangement.state()
        assertEquals(arrangement.firstGeneration + 1, state.registeredGeneration)
        assertNull(state.retryAfterEpochMs)
    }

    @Test
    fun givenTheSameTokenIsSavedWhileTheWindowIsWritten_thenTheWindowStays() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        val barrier = arrangement.blockStateWrite { it.retryAfterEpochMs != null }
        arrangement.start()

        launch { arrangement.saveToken(MOCK_TOKEN) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()
        repeat(3) { arrangement.saveToken(MOCK_TOKEN) }
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - 1.milliseconds)
        runCurrent()

        assertEquals(1, arrangement.registerCalls)
        assertEquals(arrangement.firstGeneration, arrangement.state().retryGeneration)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
    }

    @Test
    fun givenANewTokenDuringTheWait_thenAnAttemptRightAwayAndTheBackoffKeepsGrowing() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        arrangement.saveToken(NEW_TOKEN)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(2.days.inWholeMilliseconds, arrangement.state().backoffMs)
        assertEquals(arrangement.firstGeneration + 1, arrangement.state().retryGeneration)
    }

    @Test
    fun givenANewTokenDuringTheRequest_thenTheRequestRestartsForTheNewToken() = runTest {
        val arrangement = Arrangement(this)
        val request = Barrier().also { arrangement.registerBarrier = it }
        arrangement.start()
        assertTrue(request.reached.isCompleted)
        arrangement.saveToken(NEW_TOKEN)
        runCurrent()
        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_A to NEW_TOKEN), arrangement.registered)
        assertEquals(arrangement.firstGeneration + 1, arrangement.state().registeredGeneration)
    }

    @Test
    fun givenSuccessIsBeingApplied_thenTheNextAttemptOnlyStartsAfterIt() = runTest {
        val arrangement = Arrangement(this)
        val barrier = arrangement.blockStateWrite { it.registeredGeneration != null }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        launch { arrangement.saveToken(NEW_TOKEN) }
        runCurrent()
        // No second request while the first result is still being written.
        assertEquals(1, arrangement.registerCalls)
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_A to NEW_TOKEN), arrangement.registered)
        val state = arrangement.state()
        assertEquals(arrangement.firstGeneration + 1, state.registeredGeneration)
        assertFalse(state.pending)
    }

    @Test
    fun givenARequestComesInWhileSuccessIsApplied_thenItIsNotLost() = runTest {
        val arrangement = Arrangement(this)
        val barrier = arrangement.blockStateWrite { it.registeredGeneration != null }
        arrangement.start()

        launch { arrangement.pushTokens.setUpdateFirebaseTokenFlag(true) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.state().pending)
    }

    @Test
    fun givenSuccessAfterAppNotFound_thenTheAutomaticWebSocketIsTurnedOffAndTheWindowForgotten() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(listOf(true, false), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.cleanupPending)
        assertNull(state.backoffMs)
    }

    @Test
    fun givenTheUserHadTheWebSocketOn_thenSuccessLeavesItOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.webSocketOn = true
        arrangement.start()
        assertFalse(arrangement.state().webSocketAutoEnabled)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
    }

    @Test
    fun givenTheUserTurnsTheWebSocketOnWhileTheCleanupRuns_thenItStaysOn() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        val barrier = Barrier().also { arrangement.statusReadBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        launch { arrangement.userToggle(true) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(false, true), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
        assertFalse(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenTheUserTurnsTheWebSocketOffWhileTheFallbackRuns_thenItIsNotMarkedAutomaticAndStaysOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        val barrier = Barrier().also { arrangement.statusReadBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        launch { arrangement.userToggle(false) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
    }

    @Test
    fun givenTheUserTurnsTheWebSocketOnAfterTheAutomaticFallback_thenSuccessLeavesItOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        arrangement.userToggle(true)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(listOf(true, true), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
    }

    @Test
    fun givenMdmEnforcesTheWebSocket_thenSuccessNeverTurnsItOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.mdm(true)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)
    }

    @Test
    fun givenMdmEnforcesTheWebSocketWhileTheCleanupRuns_thenItEndsUpOn() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        val barrier = Barrier().also { arrangement.statusReadBarrier = it }
        arrangement.start()

        launch { arrangement.mdm(true) }
        runCurrent()
        barrier.release.complete(Unit)
        runCurrent()

        assertTrue(arrangement.webSocketOn)
        assertFalse(arrangement.state().webSocketAutoEnabled)
    }

    // ---- Unknown websocket status ----------------------------------------------------------------------------------

    @Test
    fun givenTheStatusCannotBeReadAtAppNotFound_thenNoMarkerAndNothingIsTurnedOffLater() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.webSocketOn = true // by the user, but unreadable right now
        arrangement.statusReadFails = true
        arrangement.start()
        val state = arrangement.state()
        assertFalse(state.webSocketAutoEnabled)
        assertTrue(state.webSocketFallbackPending)
        assertEquals(emptyList(), arrangement.webSocketWrites)

        arrangement.statusReadFails = false
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
    }

    @Test
    fun givenTheStatusCouldNotBeReadAtAppNotFound_thenTheFallbackIsRetriedOnTheNextStart() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.statusReadFails = true
        arrangement.start()
        assertFalse(arrangement.webSocketOn)

        arrangement.statusReadFails = false
        arrangement.restart()
        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().webSocketFallbackPending)
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenForcingTheWebSocketFailed_thenItIsRetriedOnTheNextStart() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.statusWriteFails = true
        arrangement.start()
        assertTrue(arrangement.state().webSocketFallbackPending)

        arrangement.statusWriteFails = false
        arrangement.restart()
        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)
    }

    @Test
    fun givenTheStatusCannotBeReadDuringTheCleanup_thenItIsResumedOnTheNextStart() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        arrangement.statusReadFails = true
        arrangement.start()
        assertTrue(arrangement.state().cleanupPending)
        assertTrue(arrangement.webSocketOn)

        arrangement.statusReadFails = false
        arrangement.restart()
        assertFalse(arrangement.webSocketOn)
        assertFalse(arrangement.state().cleanupPending)
        assertEquals(0, arrangement.registerCalls)
    }

    // ---- Restart after partial work ---------------------------------------------------------------------------------

    @Test
    fun givenTheProcessDiedRightAfterTheSuccessWasRecorded_thenTheCleanupIsResumedAtStart() = runTest {
        val server = ServerRow(supported = false)
        val arrangement = Arrangement(this, server = server).withCleanupPending()
        arrangement.start()
        assertEquals(0, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertTrue(server.supported)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenTurningTheWebSocketOffFails_thenTheCleanupStaysPendingAndTheServerFlagWaits() = runTest {
        val server = ServerRow(supported = false)
        val arrangement = Arrangement(this, server = server).withCleanupPending()
        arrangement.statusWriteFails = true
        arrangement.start()
        assertTrue(arrangement.state().cleanupPending)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertFalse(server.supported)

        arrangement.statusWriteFails = false
        arrangement.restart()
        assertFalse(arrangement.state().cleanupPending)
        assertFalse(arrangement.webSocketOn)
        assertTrue(server.supported)
    }

    // ---- Token changes that are not announced, or announced late ------------------------------------------------

    @Test
    fun givenTheAnnouncementFailed_thenARunningAccountStillRegistersTheNewToken() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        val saved = arrangement.saveTokenWithoutAnnouncement(NEW_TOKEN)
        runCurrent()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
        assertEquals(saved.generation, arrangement.state().registeredGeneration)
    }

    @Test
    fun givenTheTokenStorageWasCreatedAgain_thenASmallerGenerationIsStillRegistered() = runTest {
        val arrangement = Arrangement(this, initialGeneration = 1_000_000).withRegistered()
        arrangement.start()
        arrangement.tokens.wipe()
        arrangement.tokens.nextFirstGeneration = 3
        arrangement.saveToken(NEW_TOKEN)
        runCurrent()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
        assertEquals(3L, arrangement.state().registeredGeneration)
        assertEquals(3L, arrangement.state().tokenGeneration)
    }

    @Test
    fun givenALateAnnouncementAfterAppNotFoundForTheNewToken_thenItsWindowStays() = runTest {
        val arrangement = Arrangement(this).withRegistered().withResults(APP_NOT_FOUND)
        arrangement.start()
        val saved = arrangement.saveTokenWithoutAnnouncement(NEW_TOKEN)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        val window = arrangement.state().retryAfterEpochMs
        assertEquals(saved.generation, arrangement.state().retryGeneration)

        arrangement.pushTokens.onNotificationTokenSaved(saved.generation)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        assertEquals(window, arrangement.state().retryAfterEpochMs)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
    }

    @Test
    fun givenTheTokenChangesBetweenTheSuccessAndItsCleanup_thenTheWebSocketStaysOnForTheNewToken() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, Either.Right(Unit), APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.webSocketOn)
        val barrier = arrangement.blockStateWrite { it.cleanupPending && it.registeredGeneration != null }
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertTrue(barrier.reached.isCompleted)

        val saved = arrangement.saveTokenWithoutAnnouncement(NEW_TOKEN)
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to MOCK_TOKEN, CLIENT_A to MOCK_TOKEN, CLIENT_A to NEW_TOKEN), arrangement.registered)
        // The old success never turned the websocket off: the new token was rejected again.
        assertEquals(listOf(true), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
        val state = arrangement.state()
        assertTrue(state.webSocketAutoEnabled)
        assertFalse(state.cleanupPending)
        assertEquals(saved.generation, state.retryGeneration)
    }

    @Test
    fun givenAPendingCleanupForAnOldToken_thenItDoesNotTurnTheWebSocketOff() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        arrangement.saveTokenWithoutAnnouncement(NEW_TOKEN)
        arrangement.withResults(APP_NOT_FOUND)
        arrangement.start()
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
    }

    // ---- Websocket fallback retries in the same run --------------------------------------------------------------

    @Test
    fun givenForcingTheWebSocketFails_thenItIsRetriedShortlyInTheSameRun() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.statusWriteFails = true
        arrangement.start()
        assertFalse(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketFallbackPending)

        arrangement.statusWriteFails = false
        advanceTimeBy(FALLBACK_RETRY_INITIAL_DELAY)
        runCurrent()
        assertTrue(arrangement.webSocketOn)
        val state = arrangement.state()
        assertTrue(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
        assertEquals(1, arrangement.registerCalls)

        // The window itself is unchanged.
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - FALLBACK_RETRY_INITIAL_DELAY - 1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
    }

    @Test
    fun givenForcingTheWebSocketKeepsFailing_thenTheShortRetriesStopAndTheWindowIsKept() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.statusWriteFails = true
        arrangement.start()
        advanceTimeBy(1.hours)
        runCurrent()
        assertTrue(arrangement.state().webSocketFallbackPending)
        assertEquals(1, arrangement.registerCalls)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - 1.hours)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
    }

    // ---- Transient errors after an expired window ------------------------------------------------------------------

    @Test
    fun givenTransientErrorsAfterTheWindow_thenShortRetriesFollowUntilItWorks() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, NO_NETWORK, SERVER_ERROR)
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(1, arrangement.state().transientRetries)

        advanceTimeBy(1.minutes - 1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        advanceTimeBy(12.seconds + 1.milliseconds) // 1 minute plus at most 20 % jitter
        runCurrent()
        assertEquals(3, arrangement.registerCalls)

        advanceTimeBy(2.minutes + 24.seconds)
        runCurrent()
        assertEquals(4, arrangement.registerCalls)
        val state = arrangement.state()
        assertFalse(state.pending)
        assertNull(state.backoffMs)
        assertEquals(0, state.transientRetries)
        assertFalse(arrangement.webSocketOn)
    }

    @Test
    fun givenTransientErrorsKeepComing_thenTheRetriesAreBoundedAndTheWindowStartsAgain() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, NO_NETWORK, NO_NETWORK, NO_NETWORK, NO_NETWORK, NO_NETWORK, NO_NETWORK)
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 1.hours)
        runCurrent()
        // One attempt at the end of the window, five short retries, then the window again.
        assertEquals(7, arrangement.registerCalls)
        val state = arrangement.state()
        assertEquals(0, state.transientRetries)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF.inWholeMilliseconds, state.backoffMs)
        assertTrue(arrangement.webSocketOn)

        // The last short retry ran between 31 and 38 minutes after the window ended.
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - 2.hours)
        runCurrent()
        assertEquals(7, arrangement.registerCalls)
        advanceTimeBy(2.hours)
        runCurrent()
        assertEquals(8, arrangement.registerCalls)
    }

    @Test
    fun givenAPermanentErrorAfterTheWindow_thenItStopsUntilTheNextStart() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, Either.Left(serverMiscommunicationFailure(code = 403, label = "forbidden")))
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 10.days)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        arrangement.restart()
        assertEquals(3, arrangement.registerCalls)
    }

    // ---- User and MDM until the cleanup -------------------------------------------------------------------------

    @Test
    fun givenTheUserMarkerCannotBeWritten_thenTheToggleIsNotAppliedAndTheUserSettingSurvivesTheCleanup() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.userToggle(false)
        // Not applied: no user setting that is still marked as automatic.
        assertEquals(listOf(true), arrangement.webSocketWrites)
        arrangement.dao.failingWrites -= NATIVE_PUSH_STATE_KEY

        arrangement.userToggle(true)
        assertFalse(arrangement.state().webSocketAutoEnabled)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.state().cleanupPending)
        assertEquals(listOf(true, true), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
    }

    @Test
    fun givenMdmCannotReachABusyAccount_thenItIsNotWrittenAndALaterMdmRunSurvivesTheCleanup() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.accountBusy = true
        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(arrangement.mdm(true))
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertEquals(0, arrangement.bulkWrites)

        arrangement.accountBusy = false
        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, arrangement.mdm(true))
        assertFalse(arrangement.state().webSocketAutoEnabled)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 2.days)
        runCurrent()
        assertEquals(3, arrangement.registerCalls)
        assertFalse(arrangement.state().cleanupPending)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true), arrangement.webSocketWrites)
    }

    // ---- Round 5: identity changes during the cleanup ------------------------------------------------------------

    @Test
    fun givenTheClientChangesWhileTheCleanupReadsTheStatus_thenTheWebSocketIsNotTurnedOff() = runTest {
        val arrangement = Arrangement(this).withCleanupPending().withResults(APP_NOT_FOUND)
        val barrier = Barrier().also { arrangement.statusReadBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        arrangement.withClient(CLIENT_B)
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(CLIENT_B to MOCK_TOKEN), arrangement.registered)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenATokenSaveDuringTheCleanup_thenTheTokenChangesOnlyAfterTheCleanupDecided() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        val barrier = Barrier().also { arrangement.statusReadBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        launch { arrangement.saveToken(NEW_TOKEN) }
        runCurrent()
        assertEquals(MOCK_TOKEN, arrangement.tokens.token?.token)
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(false), arrangement.webSocketWrites)
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
    }

    // ---- Round 5: user and MDM settings that are recorded before they are written ---------------------------------

    @Test
    fun givenTheUserStatusWriteFails_thenTheChoiceIsWrittenAtTheNextStartAndNoAutomaticWebSocketStays() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.statusWriteFails = true
        arrangement.userToggle(false)
        assertTrue(arrangement.webSocketOn)
        assertEquals(false, arrangement.state().webSocketTarget)
        assertFalse(arrangement.state().webSocketAutoEnabled)

        arrangement.statusWriteFails = false
        arrangement.restart()
        assertFalse(arrangement.webSocketOn)
        assertNull(arrangement.state().webSocketTarget)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
    }

    @Test
    fun givenTheUserTurnsItOnAndTheWriteFails_thenTheCleanupWritesTheChoiceInsteadOfTurningItOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()
        arrangement.webSocketOn = false // e.g. turned off by another path, the status write below fails
        arrangement.statusWriteFails = true
        arrangement.userToggle(true)
        arrangement.statusWriteFails = false

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true, true), arrangement.webSocketWrites)
        assertNull(arrangement.state().webSocketTarget)
    }

    @Test
    fun givenTheUserRecordCannotBeWrittenButTheAppClaimsNothing_thenTheToggleIsStillApplied() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.userToggle(true)
        assertEquals(listOf(true), arrangement.webSocketWrites)
    }

    @Test
    fun givenTheMdmStatusWriteFails_thenTheNextStartWritesIt() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.bulkWriteFails = true
        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(arrangement.mdm(true))
        assertEquals(true, arrangement.state().webSocketTarget)
        arrangement.start()
        assertTrue(arrangement.webSocketOn)
        assertNull(arrangement.state().webSocketTarget)
        assertEquals(true, arrangement.state().webSocketMdm)
    }

    @Test
    fun givenMdmTurnedTheWebSocketOff_thenALaterAppNotFoundDoesNotTurnItOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, arrangement.mdm(false))
        arrangement.start()
        advanceTimeBy(1.hours)
        runCurrent()

        assertEquals(1, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
        assertEquals(false, state.webSocketMdm)
    }

    @Test
    fun givenMdmTurnedTheWebSocketOn_thenALaterSuccessLeavesItOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, arrangement.mdm(true))
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenMdmTurnedTheWebSocketOffAndNoStateCanBeWritten_thenAppNotFoundDoesNotForceIt() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.mdm(false)
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.start()
        assertEquals(1, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
    }

    // ---- Round 5: duplicate requests, clock, failed window writes, same token ------------------------------------

    @Test
    fun givenTheAnnouncementFollowsTheSaveWhileTheRequestRuns_thenTheRequestIsSentOnce() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        val request = Barrier().also { arrangement.registerBarrier = it }
        val saved = arrangement.saveTokenWithoutAnnouncement(NEW_TOKEN)
        runCurrent()
        assertTrue(request.reached.isCompleted)

        arrangement.pushTokens.onNotificationTokenSaved(saved.generation)
        runCurrent()
        request.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_A to NEW_TOKEN), arrangement.registered)
        assertEquals(saved.generation, arrangement.state().registeredGeneration)
    }

    @Test
    fun givenTheClockWasSetBack_thenARestartDoesNotWaitTheFullCapAgain() = runTest {
        val arrangement = Arrangement(this).withWindow(retryAfterIn = 300.days, backoff = 2.days)
        arrangement.start()
        assertEquals((arrangement.now() + 2.days).toEpochMilliseconds(), arrangement.state().retryAfterEpochMs)
        advanceTimeBy(1.days)
        runCurrent()
        arrangement.restart()

        advanceTimeBy(1.days - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenTheWindowCannotBeStored_thenTheFallbackIsStillMarkedAndASuccessAfterARestartTurnsItOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.dao.failWrite = { key, value -> key == NATIVE_PUSH_STATE_KEY && value != null && decode(value).retryAfterEpochMs != null }
        arrangement.start()
        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.dao.failWrite = { _, _ -> false }
        arrangement.restart()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
    }

    @Test
    fun givenNoStateCanBeWrittenAtAppNotFound_thenTheMarkerFollowsAndTheNextSuccessTurnsItOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.start()
        assertTrue(arrangement.webSocketOn)
        assertFalse(arrangement.state().webSocketAutoEnabled)

        arrangement.dao.failingWrites -= NATIVE_PUSH_STATE_KEY
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
    }

    @Test
    fun givenNoStateCanBeWrittenAtAppNotFound_whenTheUserChangesTheSetting_thenItIsNeverMarkedLater() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.start()
        assertTrue(arrangement.webSocketOn)

        arrangement.dao.failingWrites -= NATIVE_PUSH_STATE_KEY
        arrangement.userToggle(true)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true, true), arrangement.webSocketWrites)
    }

    @Test
    fun givenTheSameTokenIsSavedAgain_thenTheAccountRegistersAgain() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.start()
        arrangement.saveToken(MOCK_TOKEN)
        runCurrent()
        assertEquals(listOf(CLIENT_A to MOCK_TOKEN), arrangement.registered)
        assertFalse(arrangement.state().pending)
    }

    // ---- Several accounts --------------------------------------------------------------------------------------------

    @Test
    fun givenOneAccountIsBusyDuringTheTokenSave_thenItRegistersTheNewTokenWhenItIsOpened() = runTest {
        val tokens = FakeNotificationTokenRepository()
        val free = Arrangement(this, tokens = tokens, userId = TestUser.SELF.id).withRegistered()
        val busyUser = TestUser.SELF.copy(id = UserId("busy", "wire.test"))
        val busy = Arrangement(this, tokens = tokens, userId = busyUser.id).withRegistered()
        free.start()

        val sessions = mock<UserSessionScopeProvider>()
        everySuspend { sessions.open(free.userId, any<UserSessionScope.() -> PushTokenRepository>()) } returns free.pushTokens
        everySuspend {
            sessions.open(busy.userId, any<UserSessionScope.() -> PushTokenRepository>())
        } throws AccountBusyException("WireShareExt pid=1")
        val observeAccounts = mock<ObserveValidAccountsUseCase>()
        everySuspend { observeAccounts() } returns flowOf(listOf(TestUser.SELF to null, busyUser to null))
        val save = SaveNotificationTokenUseCaseImpl(tokens, observeAccounts, sessions)

        assertEquals(Result.Success, save(NEW_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID))
        runCurrent()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), free.registered)
        assertEquals(free.firstGeneration, busy.state().tokenGeneration)

        // Opened later, without any further token save.
        busy.start()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), busy.registered)
        assertEquals(free.firstGeneration + 1, busy.state().registeredGeneration)
    }

    // ---- Build default forces the websocket (switch fixed "on") ----------------------------------------------------

    @Test
    fun givenTheBuildDefaultForcesTheWebSocket_thenAppNotFoundTurnsNothingOnAndTheRetryWindowStays() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND)
        arrangement.start()

        assertEquals(1, arrangement.registerCalls)
        val state = arrangement.state()
        assertEquals((arrangement.now() + INITIAL_APP_NOT_FOUND_BACKOFF).toEpochMilliseconds(), state.retryAfterEpochMs)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF.inWholeMilliseconds, state.backoffMs)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
        assertNull(state.webSocketMdm)
        assertEquals(emptyList(), arrangement.webSocketWrites)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().cleanupPending)
        assertTrue(arrangement.server.supported)
    }

    @Test
    fun givenTheBuildDefaultForcesTheWebSocket_whenNoStateCanBeWrittenAtAppNotFound_thenNothingIsForced() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND)
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.start()
        assertEquals(emptyList(), arrangement.webSocketWrites)

        arrangement.dao.failingWrites -= NATIVE_PUSH_STATE_KEY
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)
    }

    @Test
    fun givenTheBuildDefaultAndAnOldAutomaticMarker_thenSuccessKeepsTheMarkerAndDoesNotTurnTheWebSocketOff() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true)
        arrangement.withWindow(retryAfterIn = 1.hours, backoff = INITIAL_APP_NOT_FOUND_BACKOFF)
        arrangement.start()
        // Kept at start, without a status change.
        assertTrue(arrangement.state().webSocketAutoEnabled)
        advanceTimeBy(1.hours)
        runCurrent()

        assertEquals(1, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertTrue(state.webSocketAutoEnabled)
        // The cleanup waits for a process without the build default.
        assertTrue(state.cleanupPending)
        assertNull(state.backoffMs)
        assertTrue(arrangement.server.supported)
    }

    @Test
    fun givenTheBuildDefaultAndAPendingCleanup_thenTheMarkerAndTheCleanupAreKeptAndTheWebSocketStaysOn() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withCleanupPending()
        arrangement.start()
        arrangement.restart()

        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertTrue(state.webSocketAutoEnabled)
        assertTrue(state.cleanupPending)
        assertTrue(arrangement.server.supported)
    }

    @Test
    fun givenAMarkerKeptUnderTheBuildDefault_whenTheNextProcessRunsWithoutIt_thenTheCleanupTurnsTheWebSocketOffAsBefore() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true)
        arrangement.withWindow(retryAfterIn = 1.hours, backoff = INITIAL_APP_NOT_FOUND_BACKOFF)
        arrangement.start()
        advanceTimeBy(1.hours)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)

        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertEquals(1, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(false), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.cleanupPending)
    }

    @Test
    fun givenTheBuildDefaultAndAnOldPendingFallback_thenItIsKeptWithoutTurningTheWebSocketOn() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.setState { it.copy(webSocketFallbackPending = true) }
        arrangement.start()

        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.state().webSocketFallbackPending)
        assertFalse(arrangement.state().webSocketAutoEnabled)
    }

    @Test
    fun givenAPendingFallbackKeptUnderTheBuildDefault_whenTheNextProcessRunsWithoutIt_thenItTurnsTheWebSocketOnAsBefore() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.setState { it.copy(webSocketFallbackPending = true) }
        arrangement.start()
        assertEquals(emptyList(), arrangement.webSocketWrites)

        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertEquals(listOf(true), arrangement.webSocketWrites)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().webSocketFallbackPending)
    }

    @Test
    fun givenTheBuildDefaultAndAPendingFallback_whenTheRegistrationSucceeds_thenAProcessWithoutItDoesNotTurnTheWebSocketOn() = runTest {
        // Not registered yet: the start registers, the success is applied under the build default. Push works now, so the
        // pending fallback is dropped and a later process without the build default must not turn the websocket on.
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true)
        arrangement.setState { it.copy(webSocketFallbackPending = true) }
        arrangement.start()

        assertEquals(1, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketFallbackPending)
        assertFalse(arrangement.state().pending)

        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().webSocketFallbackPending)
    }

    @Test
    fun givenTheBuildDefaultAndAPendingFallback_whenAppNotFound_thenTheFallbackIsKeptAndNothingIsTurnedOn() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND)
        arrangement.setState { it.copy(webSocketFallbackPending = true) }
        arrangement.start()

        assertEquals(1, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertTrue(arrangement.state().webSocketFallbackPending)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF.inWholeMilliseconds, arrangement.state().backoffMs)
    }

    @Test
    fun givenTheBuildDefault_whenAligned_thenTheWebSocketIsOnWithoutMdmAndTheUserOffAndTheAppMarkersAreKept() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.setState { it.copy(webSocketAutoEnabled = true, webSocketFallbackPending = true, webSocketUserOff = true) }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())

        assertTrue(arrangement.webSocketOn)
        assertEquals(1, arrangement.bulkWrites)
        val state = arrangement.state()
        assertNull(state.webSocketMdm)
        // Joe's rule: the user's "off" stays stored, a later build without the build default respects it again.
        assertTrue(state.webSocketUserOff)
        assertTrue(state.webSocketAutoEnabled)
        assertTrue(state.webSocketFallbackPending)
        assertNull(state.webSocketTarget)
        assertFalse(state.webSocketTargetByBuildDefault)
    }

    @Test
    fun givenTheUserTurnedItOff_whenAlignedAndABuildWithoutTheDefaultGetsAppNotFound_thenTheAppDoesNotTurnItOnByItself() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.userToggle(false)
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())
        assertTrue(arrangement.state().webSocketUserOff)
        assertEquals(1, arrangement.bulkWrites)

        // A build without the build default (status not touched by hand), then the bridge rejects twice.
        arrangement.newProcess(webSocketForcedByBuildDefault = false)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        // Only the user's own "off"; the app writes nothing itself (no fallback, no cleanup). The "on" written by the
        // build default stays as it is: the app neither turns it on nor off on its own.
        assertEquals(listOf(false), arrangement.webSocketWrites)
        assertEquals(1, arrangement.bulkWrites)
        val state = arrangement.state()
        assertTrue(state.webSocketUserOff)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
    }

    @Test
    fun givenAnUnwrittenUserOff_whenAlignedAndABuildWithoutTheDefaultStarts_thenTheOffIsWrittenAndAppNotFoundDoesNotTurnItOn() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.webSocketOn = true
        // The user turns it off, but the status write fails: "off" stays as the unwritten target.
        arrangement.statusWriteFails = true
        arrangement.userToggle(false)
        arrangement.statusWriteFails = false
        assertEquals(false, arrangement.state().webSocketTarget)
        assertFalse(arrangement.state().webSocketTargetByBuildDefault)

        // The alignment must not replace the user's unwritten "off" with its own "on".
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())
        assertEquals(0, arrangement.bulkWrites)
        assertEquals(false, arrangement.state().webSocketTarget)
        assertFalse(arrangement.state().webSocketTargetByBuildDefault)

        // A build without the build default, the status is not reset by hand.
        arrangement.newProcess(webSocketForcedByBuildDefault = false)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(false), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertNull(state.webSocketTarget)
        assertTrue(state.webSocketUserOff)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
    }

    @Test
    fun givenAnUnwrittenTargetForcedOnlyAtRuntime_whenABuildWithoutTheDefaultStarts_thenItIsDroppedUntilTheNextAlignment() = runTest {
        // E.g. a Play build without WEBSOCKET_ENABLED_BY_DEFAULT on a device without Google services.
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
        arrangement.bulkWriteFails = true
        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(arrangement.alignWithBuildDefault(forced = true))
        assertEquals(true, arrangement.state().webSocketTarget)
        assertTrue(arrangement.state().webSocketTargetByBuildDefault)

        // The updater does not know the app's current runtime value: no status write.
        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertFalse(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertNull(state.webSocketTarget)
        assertFalse(state.webSocketTargetByBuildDefault)
        assertNull(state.webSocketMdm)
        assertFalse(state.webSocketAutoEnabled)

        // The app's alignment at this start, still forced at runtime, turns it on.
        arrangement.bulkWriteFails = false
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault(forced = true))

        assertTrue(arrangement.webSocketOn)
        assertNull(arrangement.state().webSocketTarget)
        assertFalse(arrangement.state().webSocketTargetByBuildDefault)
    }

    @Test
    fun givenAPendingFallback_whenTheAlignmentForcedAtRuntimeFailsToWrite_thenTheFallbackIsKeptAfterARestartWithoutTheDefault() =
        runTest {
            val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
            arrangement.setState { it.copy(webSocketAutoEnabled = true, webSocketFallbackPending = true) }
            arrangement.bulkWriteFails = true

            assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(arrangement.alignWithBuildDefault(forced = true))
            // Only recorded, not written: the app's markers are not forgotten yet.
            arrangement.state().let { state ->
                assertEquals(true, state.webSocketTarget)
                assertTrue(state.webSocketTargetByBuildDefault)
                assertTrue(state.webSocketAutoEnabled)
                assertTrue(state.webSocketFallbackPending)
            }

            // The next start no longer forces the websocket at runtime (no new alignment), the fallback's write fails too.
            arrangement.statusWriteFails = true
            arrangement.newProcess(webSocketForcedByBuildDefault = false)

            assertFalse(arrangement.webSocketOn)
            assertEquals(emptyList(), arrangement.webSocketWrites)
            arrangement.state().let { state ->
                assertNull(state.webSocketTarget)
                assertFalse(state.webSocketTargetByBuildDefault)
                assertTrue(state.webSocketAutoEnabled)
                assertTrue(state.webSocketFallbackPending)
            }

            // The kept fallback still turns the websocket on.
            arrangement.statusWriteFails = false
            arrangement.restart()

            assertTrue(arrangement.webSocketOn)
            assertEquals(listOf(true), arrangement.webSocketWrites)
            assertTrue(arrangement.state().webSocketAutoEnabled)
            assertFalse(arrangement.state().webSocketFallbackPending)
        }

    @Test
    fun givenAPendingFallback_whenAlignedOnlyAtRuntime_thenTheMarkersAreForgottenOnceTheStatusIsWritten() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
        arrangement.setState { it.copy(webSocketAutoEnabled = true, webSocketFallbackPending = true) }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault(forced = true))

        assertTrue(arrangement.webSocketOn)
        val state = arrangement.state()
        assertNull(state.webSocketTarget)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
    }

    @Test
    fun givenOnlyTheAppForcesTheWebSocketAtRuntime_whenAligned_thenTheWebSocketIsOnAndTheUserOffIsKept() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
        arrangement.setState { it.copy(webSocketUserOff = true) }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault(forced = true))
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.NotForced, arrangement.alignWithBuildDefault(forced = false))

        assertTrue(arrangement.webSocketOn)
        assertEquals(1, arrangement.bulkWrites)
        assertTrue(arrangement.state().webSocketUserOff)
        assertNull(arrangement.state().webSocketTarget)
    }

    @Test
    fun givenAPendingCleanupAndAnAutomaticMarker_whenAlignedOnlyAtRuntime_thenTheUpdaterStartKeepsTheWebSocketOn() = runTest {
        val server = ServerRow(supported = false)
        val arrangement = Arrangement(this, server = server, webSocketForcedByBuildDefault = false).withCleanupPending()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault(forced = true))
        // The "on" belongs to the runtime value now: the marker is forgotten in the same write as the target.
        assertFalse(arrangement.state().webSocketAutoEnabled)
        assertTrue(arrangement.state().cleanupPending)

        arrangement.start()

        assertTrue(arrangement.webSocketOn)
        assertFalse(false in arrangement.webSocketWrites)
        val state = arrangement.state()
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.cleanupPending)
        assertNull(state.webSocketTarget)
        // Only the server flag of the cleanup is finished.
        assertTrue(server.supported)
    }

    @Test
    fun givenAPendingCleanupAndAnAutomaticMarker_whenAlignedUnderTheFixedBuildDefault_thenTheMarkerIsKept() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withCleanupPending()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault(forced = true))
        arrangement.start()

        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertTrue(arrangement.state().cleanupPending)
    }

    @Test
    fun givenAnUnwrittenBuildDefaultTarget_whenABuildWithoutTheDefaultStarts_thenItIsDroppedWithoutAStatusChange() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.bulkWriteFails = true
        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(arrangement.alignWithBuildDefault())
        assertEquals(true, arrangement.state().webSocketTarget)
        assertTrue(arrangement.state().webSocketTargetByBuildDefault)

        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertFalse(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertNull(state.webSocketTarget)
        assertFalse(state.webSocketTargetByBuildDefault)
        assertFalse(state.webSocketAutoEnabled)
    }

    @Test
    fun givenAnUnwrittenUserTarget_whenABuildWithoutTheDefaultStarts_thenItIsStillWritten() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
        arrangement.statusWriteFails = true
        arrangement.userToggle(true)
        arrangement.statusWriteFails = false
        assertEquals(true, arrangement.state().webSocketTarget)
        assertFalse(arrangement.state().webSocketTargetByBuildDefault)

        arrangement.start()

        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true), arrangement.webSocketWrites)
        assertNull(arrangement.state().webSocketTarget)
    }

    @Test
    fun givenAnOldMarkerNextToAnMdmValue_whenTheCleanupRunsUnderTheBuildDefault_thenTheMarkerAndTheCleanupAreKept() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withCleanupPending()
        arrangement.setState { it.copy(webSocketMdm = true) }
        arrangement.start()

        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertTrue(state.webSocketAutoEnabled)
        assertTrue(state.cleanupPending)

        // Without the build default the cleanup handles it as before: MDM wins, the marker is dropped, nothing is off.
        arrangement.newProcess(webSocketForcedByBuildDefault = false)

        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenMdmTurnedTheWebSocketOff_whenAligned_thenTheAccountIsSkippedAndStaysOff() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, arrangement.mdm(false))
        val before = arrangement.state()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())
        arrangement.start()

        assertFalse(arrangement.webSocketOn)
        assertEquals(1, arrangement.bulkWrites)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertEquals(before, arrangement.state())
        assertEquals(false, arrangement.state().webSocketMdm)
    }

    @Test
    fun givenTheBuildDefaultIsNotForced_whenAligned_thenNothingChangesAndTheUserOffStays() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = false).withRegistered()
        arrangement.userToggle(false)
        val before = arrangement.state()
        val writes = arrangement.webSocketWrites.toList()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.NotForced, arrangement.alignWithBuildDefault(forced = false))

        assertFalse(arrangement.webSocketOn)
        assertEquals(0, arrangement.bulkWrites)
        assertEquals(writes, arrangement.webSocketWrites)
        assertEquals(before, arrangement.state())
        assertTrue(arrangement.state().webSocketUserOff)
    }

    @Test
    fun givenTheBuildDefaultIsAligned_thenAppNotFoundAndALaterSuccessDoNotToggleTheWebSocket() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withResults(APP_NOT_FOUND)
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())
        arrangement.start()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        // The app aligns again at its next start: nothing to undo.
        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, arrangement.alignWithBuildDefault())
        arrangement.restart()

        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertNull(state.webSocketMdm)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.cleanupPending)
    }

    @Test
    fun givenTheAlignStatusWriteFails_thenTheNextStartWritesItWithoutMdm() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.bulkWriteFails = true
        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(arrangement.alignWithBuildDefault())
        assertEquals(true, arrangement.state().webSocketTarget)
        assertTrue(arrangement.state().webSocketTargetByBuildDefault)

        arrangement.start()
        assertTrue(arrangement.webSocketOn)
        assertNull(arrangement.state().webSocketTarget)
        assertNull(arrangement.state().webSocketMdm)
    }

    @Test
    fun givenABusyAccount_whenAligned_thenTheFailureIsReturnedAndNothingIsWritten() = runTest {
        val arrangement = Arrangement(this, webSocketForcedByBuildDefault = true).withRegistered()
        arrangement.accountBusy = true
        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(arrangement.alignWithBuildDefault())
        assertFalse(arrangement.webSocketOn)
        assertEquals(0, arrangement.bulkWrites)
        assertEquals(emptyList(), arrangement.webSocketWrites)
    }

    // ---- Fixtures ------------------------------------------------------------------------------------------------------

    private class Barrier {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        suspend fun pass() {
            reached.complete(Unit)
            release.await()
        }
    }

    /** The ServerConfiguration row that all accounts of one backend share. */
    private class ServerRow(var supported: Boolean)

    // ---- Joe's decision: a websocket the user turned off stays off; one that is on without a marker stays on ------

    @Test
    fun givenTheUserTurnedTheWebSocketOff_thenLaterAppNotFoundNeverTurnsItOnAgain() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.state().webSocketAutoEnabled)

        arrangement.userToggle(false)
        assertTrue(arrangement.state().webSocketUserOff)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)

        // Also after a restart.
        arrangement.restart()
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF * 2)
        runCurrent()
        assertEquals(3, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertTrue(state.webSocketUserOff)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
    }

    @Test
    fun givenTheUserTurnedItOffAndTheStatusWriteFailed_thenTheNextAppNotFoundInTheSameRunWritesOffAndKeepsItOff() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        assertTrue(arrangement.webSocketOn)

        arrangement.statusWriteFails = true
        arrangement.userToggle(false)
        assertEquals(false, arrangement.state().webSocketTarget)
        assertTrue(arrangement.webSocketOn)
        arrangement.statusWriteFails = false

        // Same process: the loop did not restart for the user's choice.
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(true, false), arrangement.webSocketWrites)
        val state = arrangement.state()
        assertNull(state.webSocketTarget)
        assertTrue(state.webSocketUserOff)
        assertFalse(state.webSocketAutoEnabled)
        assertFalse(state.webSocketFallbackPending)
    }

    @Test
    fun givenTheUserTurnedItOffWithoutAnyAutomaticWebSocket_thenAppNotFoundAfterARestartLeavesItOff() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.userToggle(false)
        arrangement.setState { it.copy(pending = true) }
        arrangement.withResults(APP_NOT_FOUND)
        arrangement.start()

        assertEquals(1, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(false), arrangement.webSocketWrites)
        assertNotNull(arrangement.state().retryAfterEpochMs)
    }

    @Test
    fun givenNoStateCanBeWrittenAtAppNotFound_whenTheUserTurnedItOff_thenItIsNotForced() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.userToggle(false)
        arrangement.setState { it.copy(pending = true) }
        arrangement.withResults(APP_NOT_FOUND)
        arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY
        arrangement.start()

        assertEquals(1, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(false), arrangement.webSocketWrites)
    }

    @Test
    fun givenTheUserTurnsItOnAgain_thenTheChoiceIsForgottenAndTheWebSocketStaysOn() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND, APP_NOT_FOUND)
        arrangement.start()
        arrangement.userToggle(false)
        arrangement.userToggle(true)
        assertFalse(arrangement.state().webSocketUserOff)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 2.days)
        runCurrent()
        assertEquals(3, arrangement.registerCalls)
        // The user's "on": never claimed by the app, so the success leaves it on.
        assertTrue(arrangement.webSocketOn)
        assertEquals(listOf(true, false, true), arrangement.webSocketWrites)
        assertFalse(arrangement.state().webSocketAutoEnabled)
    }

    @Test
    fun givenTheUserTurnsItOnAgainAndTheAutomaticFallbackIsNeededLater_thenItRunsAsUsual() = runTest {
        val arrangement = Arrangement(this).withRegistered()
        arrangement.userToggle(false)
        arrangement.userToggle(true)
        // Turned off by another path (e.g. an older version), not by the user's last choice.
        arrangement.webSocketOn = false
        arrangement.setState { it.copy(pending = true) }
        arrangement.withResults(APP_NOT_FOUND)
        arrangement.start()

        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertFalse(arrangement.webSocketOn)
    }

    @Test
    fun givenTheWebSocketIsOnWithoutMarker_thenAppNotFoundAndALaterSuccessLeaveItOn() = runTest {
        // Forced on by an older version, which wrote no marker.
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.webSocketOn = true
        arrangement.start()
        assertFalse(arrangement.state().webSocketAutoEnabled)
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertTrue(arrangement.webSocketOn)
        assertEquals(emptyList(), arrangement.webSocketWrites)
        assertFalse(arrangement.state().cleanupPending)
    }

    @Test
    fun givenTurningTheWebSocketOnAgainFailsAfterAClientChangeInTheCleanup_thenTheFallbackStaysPending() = runTest {
        val arrangement = Arrangement(this).withCleanupPending()
        var writes = 0
        arrangement.onStatusWrite = {
            when (writes++) {
                0 -> arrangement.withClient(CLIENT_B) // changes during the write that turns it off
                1 -> arrangement.statusWriteFails = true // turning it on again fails
                else -> arrangement.statusWriteFails = false
            }
        }
        val barrier = Barrier().also { arrangement.registerBarrier = it }
        arrangement.start()
        assertTrue(barrier.reached.isCompleted)

        // The new client's loop ran the pending fallback before its request: channel and marker are back.
        assertTrue(arrangement.webSocketOn)
        assertTrue(arrangement.state().webSocketAutoEnabled)
        assertFalse(arrangement.state().webSocketFallbackPending)
        barrier.release.complete(Unit)
        runCurrent()

        assertEquals(listOf(CLIENT_B to MOCK_TOKEN), arrangement.registered)
        assertFalse(arrangement.webSocketOn)
        assertEquals(listOf(false, true, false), arrangement.webSocketWrites)
    }

    private class Arrangement(
        private val testScope: TestScope,
        val tokens: FakeNotificationTokenRepository = FakeNotificationTokenRepository(),
        val server: ServerRow = ServerRow(supported = true),
        val userId: UserId = MOCK_USER_ID,
        initialToken: String? = MOCK_TOKEN,
        initialGeneration: Long? = null,
        webSocketForcedByBuildDefault: Boolean = false,
    ) {
        val dao = FakeMetadataDAO()
        val pushTokens = PushTokenDataSource(dao, Mutex())
        private val webSocketLock = Mutex()
        private val tokenSaveLock = Mutex()
        private val clientRepository: ClientRepository = mock(mode = MockMode.autoUnit)
        private val sessionRepository: SessionRepository = mock(mode = MockMode.autoUnit)
        private val clients = MutableStateFlow<ClientId?>(ClientId(CLIENT_A))
        val events = mutableListOf<String>()

        /** Every request: application id, client, token, transport. */
        val requests = mutableListOf<List<String>>()
        val registered: List<Pair<String, String>> get() = requests.map { it[1] to it[2] }
        val registerCalls: Int get() = requests.size
        private val results = ArrayDeque<Either<NetworkFailure, Unit>>()

        var registerBarrier: Barrier? = null
        var clientReadBarrier: Barrier? = null
        var statusReadBarrier: Barrier? = null

        var webSocketOn = false
        var statusReadFails = false
        var statusWriteFails = false

        /** Runs before every status write (before [statusWriteFails] is checked). */
        var onStatusWrite: ((Boolean) -> Unit)? = null
        val webSocketWrites = mutableListOf<Boolean>()
        var bulkWrites = 0
        var bulkWriteFails = false

        private val clock = object : Clock {
            override fun now(): Instant = START + testScope.testScheduler.currentTime.milliseconds
        }
        private var updater = newUpdater(webSocketForcedByBuildDefault)
        private val userToggleUseCase =
            PersistPersistentWebSocketConnectionStatusUseCaseImpl(userId, sessionRepository, pushTokens, webSocketLock)
        private val sessions = mock<UserSessionScopeProvider>()
        private val mdmUseCase = SetPersistentWebSocketForAllUsersUseCaseImpl(sessionRepository, sessions, webSocketLock)
        private val alignUseCase =
            AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(sessionRepository, sessions, webSocketForcedByBuildDefault, webSocketLock)

        private fun newUpdater(webSocketForcedByBuildDefault: Boolean) = PushTokenUpdater(
            clientRepository, tokens, pushTokens, sessionRepository, userId, clock, webSocketLock, tokenSaveLock,
            webSocketForcedByBuildDefault
        )
        private var job: Job? = null

        /** Generation of the initial token; random like after a fresh token storage, unless given. */
        var firstGeneration: Long = 0
            private set

        /** The account is held by another process (only on Apple), for MDM. */
        var accountBusy = false

        init {
            tokens.nextFirstGeneration = initialGeneration
            initialToken?.let { tokens.persistNotificationToken(it, MOCK_TRANSPORT, MOCK_APP_ID) }
            firstGeneration = tokens.token?.generation ?: 0
            dao.onWrite = { key -> if (key == NATIVE_PUSH_STATE_KEY) events += "state" }
            everySuspend { clientRepository.observeCurrentClientId() } returns clients
            everySuspend { clientRepository.currentClientId() } calls {
                clientReadBarrier?.let { clientReadBarrier = null; it.pass() }
                clients.value?.let { Either.Right(it) } ?: Either.Left(StorageFailure.DataNotFound)
            }
            everySuspend { clientRepository.registerToken(any(), any(), any(), any()) } calls { (senderId: String, client: String, token: String, transport: String) ->
                requests += listOf(senderId, client, token, transport)
                registerBarrier?.let { registerBarrier = null; it.pass() }
                results.removeFirstOrNull() ?: Either.Right(Unit)
            }
            everySuspend { sessionRepository.isNativePushSupportedByServer(any()) } calls { Either.Right(server.supported) }
            everySuspend { sessionRepository.setNativePushSupportedByServer(any(), any()) } calls { (_: UserId, supported: Boolean) ->
                server.supported = supported
                Either.Right(Unit)
            }
            everySuspend { sessionRepository.persistentWebSocketStatus(any()) } calls {
                statusReadBarrier?.let { statusReadBarrier = null; it.pass() }
                if (statusReadFails) Either.Left(StorageFailure.Generic(IllegalStateException("read failed"))) else Either.Right(webSocketOn)
            }
            everySuspend { sessionRepository.updatePersistentWebSocketStatus(any(), any()) } calls { (_: UserId, enabled: Boolean) ->
                onStatusWrite?.invoke(enabled)
                if (statusWriteFails) {
                    Either.Left(StorageFailure.Generic(IllegalStateException("write failed")))
                } else {
                    events += "websocket"
                    webSocketWrites += enabled
                    webSocketOn = enabled
                    Either.Right(Unit)
                }
            }
            everySuspend { sessionRepository.allValidSessions() } returns Either.Right(listOf(AccountInfo.Valid(userId)))
            everySuspend { sessionRepository.setPersistentWebSocketEnabled(any(), any()) } calls { (_: List<UserId>, enabled: Boolean) ->
                if (bulkWriteFails) return@calls Either.Left(StorageFailure.Generic(IllegalStateException("write failed")))
                bulkWrites++
                webSocketOn = enabled
                Either.Right(Unit)
            }
            // MDM: every account valid when it runs (as before the build default).
            everySuspend { sessionRepository.setAllPersistentWebSocketEnabled(any()) } calls { (enabled: Boolean) ->
                if (bulkWriteFails) return@calls Either.Left(StorageFailure.Generic(IllegalStateException("write failed")))
                bulkWrites++
                webSocketOn = enabled
                Either.Right(Unit)
            }
            everySuspend { sessions.open(any(), any<UserSessionScope.() -> PushTokenRepository>()) } calls {
                if (accountBusy) throw AccountBusyException("WireShareExt pid=1")
                pushTokens
            }
        }

        fun now(): Instant = clock.now()

        suspend fun state(): NativePushState = (pushTokens.getNativePushState() as Either.Right).value

        suspend fun setState(transform: (NativePushState) -> NativePushState) {
            pushTokens.updateNativePushState<Unit> { NativePushStateTransition(transform(it), Unit) }
        }

        private val currentGeneration: Long get() = tokens.token?.generation ?: 0

        suspend fun withRegistered() = apply {
            val generation = currentGeneration
            setState { it.copy(pending = false, registeredClientId = CLIENT_A, registeredGeneration = generation, tokenGeneration = generation) }
        }

        suspend fun withWindow(retryAfterIn: Duration, backoff: Duration?) = apply {
            val generation = currentGeneration
            setState {
                it.copy(
                    retryAfterEpochMs = (now() + retryAfterIn).toEpochMilliseconds(),
                    retryClientId = CLIENT_A,
                    retryGeneration = generation,
                    backoffMs = backoff?.inWholeMilliseconds,
                    webSocketAutoEnabled = true,
                )
            }
            webSocketOn = true
        }

        /** A success was recorded, but the process died before the websocket went off again. */
        suspend fun withCleanupPending() = apply {
            withRegistered()
            setState { it.copy(cleanupPending = true, webSocketAutoEnabled = true) }
            webSocketOn = true
        }

        fun withClient(clientId: String?) = apply { clients.value = clientId?.let { ClientId(it) } }

        fun withResults(vararg result: Either<NetworkFailure, Unit>) = apply { results.addAll(result) }

        /** Suspends the next write of the state that matches [predicate] until the returned barrier is released. */
        fun blockStateWrite(predicate: (NativePushState) -> Boolean): Barrier {
            val barrier = Barrier()
            var armed = true
            dao.beforeWrite = { key, value ->
                if (armed && key == NATIVE_PUSH_STATE_KEY && value != null && predicate(decode(value))) {
                    armed = false
                    barrier.pass()
                }
            }
            return barrier
        }

        /** What SaveNotificationTokenUseCase does for one account. */
        suspend fun saveToken(token: String) {
            val saved = tokenSaveLock.withLock { saveTokenWithoutAnnouncement(token) }
            if (saved.changed) pushTokens.onNotificationTokenSaved(saved.generation) else pushTokens.setUpdateFirebaseTokenFlag(true)
        }

        /** A token save whose announcement to this account failed (or did not happen yet). */
        fun saveTokenWithoutAnnouncement(token: String): SavedNotificationToken =
            (tokens.persistNotificationToken(token, MOCK_TRANSPORT, MOCK_APP_ID) as Either.Right).value

        suspend fun userToggle(enabled: Boolean) = userToggleUseCase(enabled)

        suspend fun mdm(enabled: Boolean) = mdmUseCase(enabled)

        /** [forced]: the app's runtime value; the fixed build value is the arrangement's webSocketForcedByBuildDefault. */
        suspend fun alignWithBuildDefault(forced: Boolean = true) = alignUseCase(forced)

        fun start() {
            job = testScope.backgroundScope.launch { updater.monitorTokenChanges() }
            testScope.runCurrent()
        }

        fun stop() {
            job?.cancel()
            testScope.runCurrent()
        }

        fun restart() {
            stop()
            start()
        }

        /** A new process (nothing kept in memory), e.g. of a build with another build default. */
        fun newProcess(webSocketForcedByBuildDefault: Boolean) {
            stop()
            updater = newUpdater(webSocketForcedByBuildDefault)
            start()
        }
    }

    companion object {
        private const val MOCK_TOKEN = "7239"
        private const val NEW_TOKEN = "8240"
        private const val MOCK_TRANSPORT = "GCM"
        private const val MOCK_APP_ID = "applicationId"
        private const val CLIENT_A = "clientA"
        private const val CLIENT_B = "clientB"
        private val MOCK_USER_ID = UserId("self", "wire.com")
        private val START = Instant.fromEpochMilliseconds(1_800_000_000_000)
        private val APP_NOT_FOUND = Either.Left(serverMiscommunicationFailure(code = 404, label = "app-not-found"))
        private val NO_NETWORK = Either.Left(NetworkFailure.NoNetworkConnection(null))
        private val SERVER_ERROR = Either.Left(
            NetworkFailure.ServerMiscommunication(KaliumException.ServerError(GenericAPIErrorResponse(503, "", "unavailable")))
        )
        private val json = Json { ignoreUnknownKeys = true }

        private fun decode(value: String): NativePushState = json.decodeFromString(NativePushState.serializer(), value)
    }
}
