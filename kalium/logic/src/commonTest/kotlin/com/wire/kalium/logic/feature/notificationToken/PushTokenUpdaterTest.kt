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
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.INITIAL_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.MAX_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.nextAppNotFoundBackoff
import com.wire.kalium.logic.feature.user.ObserveValidAccountsUseCase
import com.wire.kalium.logic.feature.user.webSocketStatus.PersistPersistentWebSocketConnectionStatusUseCaseImpl
import com.wire.kalium.logic.feature.user.webSocketStatus.SetPersistentWebSocketForAllUsersUseCaseImpl
import com.wire.kalium.logic.framework.TestUser
import com.wire.kalium.logic.test_util.serverMiscommunicationFailure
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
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
        assertEquals(1L, state.registeredGeneration)
        assertFalse(state.cleanupPending)
        assertNull(state.attemptClientId)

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
        assertTrue(arrangement.state().legacyRecoveryDone)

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
    fun givenAppNotFound_thenTheWebSocketIsForcedInTheSameStepAsTheWindow() = runTest {
        val arrangement = Arrangement(this).withResults(APP_NOT_FOUND)
        arrangement.start()

        val state = arrangement.state()
        assertEquals((arrangement.now() + INITIAL_APP_NOT_FOUND_BACKOFF).toEpochMilliseconds(), state.retryAfterEpochMs)
        assertEquals(CLIENT_A, state.retryClientId)
        assertEquals(1L, state.retryGeneration)
        assertTrue(state.webSocketAutoEnabled)
        assertTrue(arrangement.webSocketOn)
        assertTrue(state.pending)
        // The websocket goes on before the state with the window is written.
        assertEquals(listOf("websocket", "state"), arrangement.events.takeLast(2))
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
        assertEquals(2L, state.registeredGeneration)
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
        assertEquals(1L, arrangement.state().retryGeneration)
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
        assertEquals(2L, arrangement.state().retryGeneration)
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
        assertEquals(2L, arrangement.state().registeredGeneration)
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
        assertEquals(2L, state.registeredGeneration)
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

    @Test
    fun givenAnInterruptedAttemptIsRecorded_thenItIsSentAgainAtStart() = runTest {
        val arrangement = Arrangement(this)
        arrangement.setState { it.copy(attemptClientId = CLIENT_A, attemptGeneration = 1) }
        arrangement.start()
        assertEquals(1, arrangement.registerCalls)
        assertNull(arrangement.state().attemptClientId)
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
        assertEquals(1L, busy.state().tokenGeneration)

        // Opened later, without any further token save.
        busy.start()
        assertEquals(listOf(CLIENT_A to NEW_TOKEN), busy.registered)
        assertEquals(2L, busy.state().registeredGeneration)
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

    private class Arrangement(
        private val testScope: TestScope,
        val tokens: FakeNotificationTokenRepository = FakeNotificationTokenRepository(),
        val server: ServerRow = ServerRow(supported = true),
        val userId: UserId = MOCK_USER_ID,
        initialToken: String? = MOCK_TOKEN,
    ) {
        val dao = FakeMetadataDAO()
        val pushTokens = PushTokenDataSource(dao, Mutex())
        private val webSocketLock = Mutex()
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
        val webSocketWrites = mutableListOf<Boolean>()

        private val clock = object : Clock {
            override fun now(): Instant = START + testScope.testScheduler.currentTime.milliseconds
        }
        private val updater = PushTokenUpdater(clientRepository, tokens, pushTokens, sessionRepository, userId, clock, webSocketLock)
        private val userToggleUseCase =
            PersistPersistentWebSocketConnectionStatusUseCaseImpl(userId, sessionRepository, pushTokens, webSocketLock)
        private val sessions = mock<UserSessionScopeProvider>()
        private val mdmUseCase = SetPersistentWebSocketForAllUsersUseCaseImpl(sessionRepository, sessions, webSocketLock)
        private var job: Job? = null

        init {
            initialToken?.let { tokens.persistNotificationToken(it, MOCK_TRANSPORT, MOCK_APP_ID) }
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
            everySuspend { sessionRepository.setAllPersistentWebSocketEnabled(any()) } calls { (enabled: Boolean) ->
                webSocketOn = enabled
                Either.Right(Unit)
            }
            everySuspend { sessions.open(any(), any<UserSessionScope.() -> PushTokenRepository>()) } returns pushTokens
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
            val saved = (tokens.persistNotificationToken(token, MOCK_TRANSPORT, MOCK_APP_ID) as Either.Right).value
            if (saved.changed) pushTokens.onNotificationTokenSaved(saved.generation)
        }

        suspend fun userToggle(enabled: Boolean) = userToggleUseCase(enabled)

        suspend fun mdm(enabled: Boolean) = mdmUseCase(enabled)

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
        private val json = Json { ignoreUnknownKeys = true }

        private fun decode(value: String): NativePushState = json.decodeFromString(NativePushState.serializer(), value)
    }
}
