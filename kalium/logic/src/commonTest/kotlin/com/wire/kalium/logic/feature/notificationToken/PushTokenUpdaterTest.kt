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
import com.wire.kalium.logic.configuration.notification.NotificationToken
import com.wire.kalium.logic.configuration.notification.NotificationTokenRepository
import com.wire.kalium.logic.data.client.ClientRepository
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.notification.FakeMetadataDAO
import com.wire.kalium.logic.data.notification.PushTokenDataSource
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_LEGACY_RECOVERY_DONE_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_RETRY_AFTER_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_RETRY_BACKOFF_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.SHOULD_UPDATE_FIREBASE_TOKEN_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.WEBSOCKET_FALLBACK_PENDING_KEY
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.INITIAL_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.MAX_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.nextAppNotFoundBackoff
import com.wire.kalium.logic.feature.user.webSocketStatus.PersistPersistentWebSocketConnectionStatusUseCaseImpl
import com.wire.kalium.logic.test_util.serverMiscommunicationFailure
import dev.mokkery.MockMode
import dev.mokkery.answering.calls
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify
import dev.mokkery.verify.VerifyMode
import dev.mokkery.verifySuspend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class PushTokenUpdaterTest {

    @Test
    fun givenFBTokenIsUpdated_thenNothingHappen() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withUpdateFirebaseTokenFlag(false)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
        arrangement.start(this)

        verifySuspend(VerifyMode.not) { arrangement.clientRepository.observeCurrentClientId() }
        verify(VerifyMode.not) { arrangement.notificationTokenRepository.getNotificationToken() }
        assertEquals(emptyList(), arrangement.flagWrites)
    }

    @Test
    fun givenFBTokenIsNotUpdatedButThereIsNoClientYet_thenNothingHappen() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(null)
        arrangement.start(this)

        verify(VerifyMode.not) { arrangement.notificationTokenRepository.getNotificationToken() }
        assertEquals(0, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.flagWrites)
    }

    @Test
    fun givenRegistrationSucceeds_thenFlagIsClearedAndRetryWindowForgotten() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = null, backoff = 2.days)
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.clientRepository.registerToken(MOCK_APP_ID, MOCK_CLIENT_ID, MOCK_TOKEN, MOCK_TRANSPORT)
        }
        assertEquals(listOf(false), arrangement.flagWrites)
        assertNull(arrangement.retryAfter)
        assertNull(arrangement.backoff)
        // Server flag already "supported": nothing to write.
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.setNativePushSupportedByServer(any(), any()) }
    }

    @Test
    fun givenAppNotFound_thenWebSocketIsForcedBeforeRetryWindowIsStored() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)

        assertEquals(listOf("websocket", "window"), arrangement.events)
        verifySuspend(VerifyMode.exactly(1)) { arrangement.sessionRepository.updatePersistentWebSocketStatus(MOCK_USER_ID, true) }
        assertEquals(arrangement.now() + INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.retryAfter)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.backoff)
        // Not permanent: the pending registration stays scheduled and no global "unsupported" is stored.
        assertEquals(emptyList(), arrangement.flagWrites)
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.setNativePushSupportedByServer(any(), any()) }
    }

    @Test
    fun givenPendingRetryWindow_thenNoAttemptBeforeItEndsAndExactlyOneAfter() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START + 1.days, backoff = 1.days)
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)
        assertEquals(0, arrangement.registerCalls)

        advanceTimeBy(1.days - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)

        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
        assertNull(arrangement.retryAfter)
    }

    @Test
    fun givenRepeatedAppNotFound_thenOneAttemptPerWindowAndBackoffGrows() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals(1, arrangement.registerCalls)
        assertEquals(1.days, arrangement.backoff)

        advanceTimeBy(1.days + 1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(2.days, arrangement.backoff)

        advanceTimeBy(1.days)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)

        advanceTimeBy(1.days)
        runCurrent()
        assertEquals(3, arrangement.registerCalls)
        assertEquals(4.days, arrangement.backoff)
    }

    @Test
    fun givenExpiredWindowAtAppStart_thenOneAttemptRightAway() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START - 1.milliseconds, backoff = 4.days)
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(MAX_APP_NOT_FOUND_BACKOFF, arrangement.backoff)
        assertEquals(arrangement.now() + MAX_APP_NOT_FOUND_BACKOFF, arrangement.retryAfter)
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
    fun givenOtherErrors_thenNoRetryWindowAndNoWebSocketChange() = runTest {
        val failures = listOf(
            serverMiscommunicationFailure(code = 404, label = "not-found"),
            serverMiscommunicationFailure(code = 403, label = "forbidden"),
            serverMiscommunicationFailure(code = 500, label = "app-not-found"),
            serverMiscommunicationFailure(code = 503, label = "unavailable"),
        )
        for (failure in failures) {
            val arrangement = Arrangement(testScheduler)
                .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
                .withRegisterTokenResult(Either.Left(failure))
            arrangement.start(this)

            assertEquals(1, arrangement.registerCalls)
            assertNull(arrangement.retryAfter)
            assertNull(arrangement.backoff)
            assertEquals(emptyList(), arrangement.flagWrites)
            verifySuspend(VerifyMode.not) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any()) }
            arrangement.stop()
        }
    }

    @Test
    fun givenLegacyPermanentOptOutWithoutWindow_thenOneRetryAndSuccessMarksSupported() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withLegacyOptOut()
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(listOf(true, false), arrangement.flagWrites)
        assertEquals(true, arrangement.server.supported)
        assertEquals(listOf<String?>("true"), arrangement.dao.writesOf(NATIVE_PUSH_LEGACY_RECOVERY_DONE_KEY))
    }

    @Test
    fun givenLegacyOptOutAndAppNotFoundAgain_thenRetryWindowIsStored() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withLegacyOptOut()
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.backoff)
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.setNativePushSupportedByServer(any(), any()) }
    }

    @Test
    fun legacyRecoveryRunsOncePerAccountAndNotAgainAfterARestart() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withLegacyOptOut()
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Left(serverMiscommunicationFailure(code = 503, label = "unavailable")))
        arrangement.start(this)
        assertEquals(1, arrangement.registerCalls)
        arrangement.stop()

        // Pending flag still set from the recovery: retried, but no second recovery write.
        arrangement.withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)
        arrangement.stop()
        arrangement.start(this)

        assertEquals(2, arrangement.registerCalls)
        assertEquals(listOf(true, false), arrangement.flagWrites)
    }

    @Test
    fun givenLegacyOptOutButWindowPending_thenNoExtraRetryIsScheduled() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withLegacyOptOut()
            .withRetryWindow(retryAfter = START + 1.days, backoff = 1.days)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(0, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.flagWrites)
        assertEquals(listOf<String?>("true"), arrangement.dao.writesOf(NATIVE_PUSH_LEGACY_RECOVERY_DONE_KEY))
    }

    @Test
    fun twoLegacyAccountsSharingOneServerRowBothRecoverInEitherStartOrder() = runTest {
        for (firstStarts in listOf("a", "b")) {
            val server = ServerRow(supported = false)
            val accountA = Arrangement(testScheduler, server, UserId("a", "wire.com"))
                .withLegacyOptOut()
                .withCurrentClientId(ClientId("client-a"))
                .withRegisterTokenResult(Either.Right(Unit))
            val accountB = Arrangement(testScheduler, server, UserId("b", "wire.com"))
                .withLegacyOptOut()
                .withCurrentClientId(ClientId("client-b"))
                .withRegisterTokenResult(Either.Right(Unit))
            val (first, second) = if (firstStarts == "a") accountA to accountB else accountB to accountA

            first.start(this)
            // The first success flips the shared row before the second account even starts.
            assertEquals(true, server.supported)
            second.start(this)

            assertEquals(1, accountA.registerCalls)
            assertEquals(1, accountB.registerCalls)
            assertEquals(listOf(true, false), accountA.flagWrites)
            assertEquals(listOf(true, false), accountB.flagWrites)
            first.stop()
            second.stop()
        }
    }

    @Test
    fun givenPendingRetryWindow_whenTokenIsRefreshed_thenAttemptRightAwayAndBackoffKeepsGrowing() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START + 3.days, backoff = 2.days)
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals(0, arrangement.registerCalls)

        arrangement.refreshToken(NEW_TOKEN)
        runCurrent()

        assertEquals(1, arrangement.registerCalls)
        assertEquals(listOf(NEW_TOKEN), arrangement.sentTokens)
        assertEquals(4.days, arrangement.backoff)
    }

    @Test
    fun whenTokenIsRefreshedDuringTheRequest_thenTheRequestRestartsForTheNewToken() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        val gate = arrangement.blockNextRegistration()
        arrangement.start(this)
        assertEquals(listOf(MOCK_TOKEN), arrangement.sentTokens)

        // Flag already true: only the refresh id restarts the running registration.
        arrangement.refreshToken(NEW_TOKEN)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(MOCK_TOKEN, NEW_TOKEN), arrangement.sentTokens)
        assertEquals(listOf(true, false), arrangement.flagWrites)
    }

    @Test
    fun givenSuccessForTheOldToken_whenANewTokenWasSavedMeanwhile_thenPendingFlagIsNotCleared() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        val gate = arrangement.blockNextRegistration()
        arrangement.start(this)

        // SaveNotificationTokenUseCase persists the token before it marks any account.
        arrangement.currentToken = NotificationToken(NEW_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID)
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(MOCK_TOKEN, NEW_TOKEN), arrangement.sentTokens)
        // No "false" for the old token: only the one after the new token was registered.
        assertEquals(listOf(false), arrangement.flagWrites)
    }

    @Test
    fun givenAppNotFoundForTheOldToken_whenANewTokenWasSavedMeanwhile_thenTheNewTokenIsNotBlocked() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        val gate = arrangement.blockNextRegistration()
        arrangement.start(this)

        arrangement.currentToken = NotificationToken(NEW_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID)
        arrangement.withRegisterTokenResult(Either.Right(Unit))
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(MOCK_TOKEN, NEW_TOKEN), arrangement.sentTokens)
        assertNull(arrangement.retryAfter)
        assertEquals(listOf(false), arrangement.flagWrites)
    }

    @Test
    fun givenAppNotFoundAndTokenReplacedRightAfterTheWindowWasStored_thenTheWindowIsCleared() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        // The token changes between the request and the end of storing the window.
        arrangement.dao.onWrite = { key ->
            if (key == NATIVE_PUSH_RETRY_AFTER_KEY && arrangement.currentToken.token == MOCK_TOKEN) {
                arrangement.currentToken = NotificationToken(NEW_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID)
                arrangement.withRegisterTokenResult(Either.Right(Unit))
            }
        }
        arrangement.start(this)

        assertEquals(listOf(MOCK_TOKEN, NEW_TOKEN), arrangement.sentTokens)
        assertNull(arrangement.retryAfter)
    }

    @Test
    fun givenClockWasSetBack_thenTheWaitIsCappedByTheStoredBackoff() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            // Deadline written with a clock far in the future, then the clock went back.
            .withRetryWindow(retryAfter = START + 300.days, backoff = 2.days)
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        advanceTimeBy(2.days - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenDeadlineWithoutBackoff_thenTheWaitIsCappedAtTheFirstStep() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START + 30.days, backoff = null)
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)
    }

    @Test
    fun givenClientIsRemovedDuringTheWait_thenTheRetryIsCancelled() = runTest {
        val clients = MutableStateFlow<ClientId?>(ClientId(MOCK_CLIENT_ID))
        val arrangement = Arrangement(testScheduler)
            .withRetryWindow(retryAfter = START + 1.days, backoff = 1.days)
            .withRegisterTokenResult(Either.Right(Unit))
        everySuspend { arrangement.clientRepository.observeCurrentClientId() } returns clients
        arrangement.start(this)

        clients.value = null
        runCurrent()
        advanceTimeBy(2.days)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)

        clients.value = ClientId("new-client")
        runCurrent()
        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.clientRepository.registerToken(MOCK_APP_ID, "new-client", MOCK_TOKEN, MOCK_TRANSPORT)
        }
    }

    @Test
    fun givenRegistrationIsNoLongerPendingDuringTheWait_thenTheRetryIsCancelled() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START + 1.days, backoff = 1.days)
        arrangement.start(this)

        arrangement.pushTokens.setUpdateFirebaseTokenFlag(false)
        runCurrent()
        advanceTimeBy(2.days)
        runCurrent()
        assertEquals(0, arrangement.registerCalls)
    }

    @Test
    fun givenRetryWindowCannotBeStored_thenTheProcessStillWaitsOneBackoffBeforeTheNextAttempt() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.dao.failingWrites += NATIVE_PUSH_RETRY_AFTER_KEY
        arrangement.start(this)
        assertEquals(1, arrangement.registerCalls)

        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF - 1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.registerCalls)

        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        // The backoff written before the failing deadline keeps growing.
        assertEquals(2.days, arrangement.backoff)
        arrangement.stop()

        // Still pending after a restart.
        arrangement.dao.failingWrites.clear()
        arrangement.withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)
        assertEquals(3, arrangement.registerCalls)
        assertEquals(listOf(false), arrangement.flagWrites)
    }

    @Test
    fun givenForcingTheWebSocketFailed_thenItIsRetriedOnTheNextRun() = runTest {
        var webSocketFails = true
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        everySuspend { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any()) } calls {
            if (webSocketFails) Either.Left(StorageFailure.DataNotFound) else Either.Right(Unit)
        }
        arrangement.start(this)
        assertEquals(listOf<String?>("true"), arrangement.dao.writesOf(WEBSOCKET_FALLBACK_PENDING_KEY))
        arrangement.stop()

        webSocketFails = false
        arrangement.start(this)
        // Retried at start although the window is still running, then remembered as done.
        assertEquals(1, arrangement.registerCalls)
        verifySuspend(VerifyMode.exactly(2)) { arrangement.sessionRepository.updatePersistentWebSocketStatus(MOCK_USER_ID, true) }
        assertNull(arrangement.dao.values.value[WEBSOCKET_FALLBACK_PENDING_KEY])
    }

    @Test
    fun givenWebSocketWasEnabledAutomatically_whenNativePushWorksAgain_thenItIsTurnedOff() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals(true, arrangement.webSocketOn)
        assertEquals("true", arrangement.dao.values.value[PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY])

        arrangement.withRegisterTokenResult(Either.Right(Unit))
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 1.milliseconds)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertEquals(false, arrangement.webSocketOn)
        assertNull(arrangement.dao.values.value[PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY])
    }

    @Test
    fun givenUserHadEnabledTheWebSocket_whenNativePushWorksAgain_thenItStaysOn() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.webSocketOn = true
        arrangement.start(this)
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any()) }
        assertNull(arrangement.dao.values.value[PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY])

        arrangement.withRegisterTokenResult(Either.Right(Unit))
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 1.milliseconds)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertEquals(true, arrangement.webSocketOn)
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), false) }
    }

    @Test
    fun givenUserChangedTheSettingAfterItWasEnabledAutomatically_whenNativePushWorksAgain_thenItStaysOn() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals("true", arrangement.dao.values.value[PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY])

        // The network settings toggle: off and on again.
        val userToggle = PersistPersistentWebSocketConnectionStatusUseCaseImpl(
            MOCK_USER_ID,
            arrangement.sessionRepository,
            arrangement.pushTokens
        )
        userToggle(false)
        userToggle(true)
        assertNull(arrangement.dao.values.value[PERSISTENT_WEBSOCKET_AUTO_ENABLED_KEY])

        arrangement.withRegisterTokenResult(Either.Right(Unit))
        advanceTimeBy(INITIAL_APP_NOT_FOUND_BACKOFF + 1.milliseconds)
        runCurrent()

        assertEquals(2, arrangement.registerCalls)
        assertEquals(true, arrangement.webSocketOn)
    }

    @Test
    fun apnsTransportsAreSentWithTheExactTokenClientAndApplication() = runTest {
        for (transport in listOf("APNS", "APNS_SANDBOX")) {
            val arrangement = Arrangement(testScheduler)
                .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
                .withNotificationToken(Either.Right(NotificationToken("00abff", transport, "com.wire.prism.ios")))
                .withRegisterTokenResult(Either.Right(Unit))
            arrangement.start(this)

            verifySuspend(VerifyMode.exactly(1)) {
                arrangement.clientRepository.registerToken("com.wire.prism.ios", MOCK_CLIENT_ID, "00abff", transport)
            }
            assertEquals(listOf(false), arrangement.flagWrites)
            arrangement.stop()
        }
    }

    @Test
    fun tokenWaitsForClientRegistrationToComplete() = runTest {
        val clients = MutableStateFlow<ClientId?>(null)
        val arrangement = Arrangement(testScheduler)
            .withRegisterTokenResult(Either.Right(Unit))
        everySuspend { arrangement.clientRepository.observeCurrentClientId() } returns clients
        arrangement.start(this)
        assertEquals(0, arrangement.registerCalls)

        clients.value = ClientId(MOCK_CLIENT_ID)
        runCurrent()

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.clientRepository.registerToken(MOCK_APP_ID, MOCK_CLIENT_ID, MOCK_TOKEN, MOCK_TRANSPORT)
        }
    }

    @Test
    fun givenNoTokenYet_whenTheFirstTokenIsSaved_thenItIsRegistered() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withNotificationToken(Either.Left(StorageFailure.DataNotFound))
        arrangement.start(this)
        assertEquals(0, arrangement.registerCalls)

        arrangement.refreshToken(NEW_TOKEN)
        runCurrent()

        assertEquals(listOf(NEW_TOKEN), arrangement.sentTokens)
    }

    @Test
    fun failedRegistrationStaysPendingAndRetriesWhenMonitoringRestarts() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Left(serverMiscommunicationFailure(code = 503, label = "unavailable")))
        arrangement.start(this)
        assertEquals(emptyList(), arrangement.flagWrites)
        arrangement.stop()

        arrangement.withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(2, arrangement.registerCalls)
        assertEquals(listOf(false), arrangement.flagWrites)
    }

    companion object {
        private const val MOCK_TOKEN = "7239"
        private const val NEW_TOKEN = "8240"
        private const val MOCK_TRANSPORT = "GCM"
        private const val MOCK_APP_ID = "applicationId"
        private const val MOCK_CLIENT_ID = "clientId"
        private val MOCK_USER_ID = UserId("self", "wire.com")
        private val START = Instant.fromEpochMilliseconds(1_800_000_000_000)
        private val APP_NOT_FOUND = Either.Left(serverMiscommunicationFailure(code = 404, label = "app-not-found"))
    }

    /** The ServerConfiguration row that all accounts of one backend share. */
    private class ServerRow(var supported: Boolean)

    private class Arrangement(
        private val scheduler: TestCoroutineScheduler,
        val server: ServerRow = ServerRow(supported = true),
        private val userId: UserId = MOCK_USER_ID,
    ) {
        val events = mutableListOf<String>()
        val dao = FakeMetadataDAO()
        val pushTokens = PushTokenDataSource(dao)
        val clientRepository: ClientRepository = mock(mode = MockMode.autoUnit)
        val notificationTokenRepository: NotificationTokenRepository = mock(mode = MockMode.autoUnit)
        val sessionRepository: SessionRepository = mock(mode = MockMode.autoUnit)
        var currentToken = NotificationToken(MOCK_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID)
        private var tokenResult: Either<StorageFailure, NotificationToken>? = null
        var registerCalls = 0
            private set
        val sentTokens = mutableListOf<String>()
        private var registerResult: Either<NetworkFailure, Unit> = Either.Right(Unit)
        private var gate: CompletableDeferred<Unit>? = null
        var webSocketOn = false
        private var job: Job? = null

        private val clock = object : Clock {
            override fun now(): Instant = START + scheduler.currentTime.milliseconds
        }

        private val pushTokenUpdater = PushTokenUpdater(
            clientRepository,
            notificationTokenRepository,
            pushTokens,
            sessionRepository,
            userId,
            clock,
        )

        val flagWrites: List<Boolean>
            get() = dao.writesOf(SHOULD_UPDATE_FIREBASE_TOKEN_KEY).map { it.toBoolean() }
        val retryAfter: Instant?
            get() = dao.values.value[NATIVE_PUSH_RETRY_AFTER_KEY]?.toLongOrNull()?.let { Instant.fromEpochMilliseconds(it) }
        val backoff: Duration?
            get() = dao.values.value[NATIVE_PUSH_RETRY_BACKOFF_KEY]?.toLongOrNull()?.milliseconds

        init {
            // Accounts that already ran the one-time legacy recovery, unless a test says otherwise.
            dao.values.value = mapOf(NATIVE_PUSH_LEGACY_RECOVERY_DONE_KEY to "true")
            val previousOnWrite = dao.onWrite
            dao.onWrite = { key -> if (key == NATIVE_PUSH_RETRY_AFTER_KEY) events += "window"; previousOnWrite(key) }
            every { notificationTokenRepository.getNotificationToken() } calls { tokenResult ?: Either.Right(currentToken) }
            everySuspend { clientRepository.registerToken(any(), any(), any(), any()) } calls { (_: String, _: String, token: String) ->
                registerCalls++
                sentTokens += token
                gate?.let { gate = null; it.await() }
                registerResult
            }
            everySuspend { sessionRepository.isNativePushSupportedByServer(any()) } calls { Either.Right(server.supported) }
            everySuspend { sessionRepository.setNativePushSupportedByServer(any(), any()) } calls { (_: UserId, supported: Boolean) ->
                server.supported = supported
                Either.Right(Unit)
            }
            everySuspend { sessionRepository.persistentWebSocketStatus(any()) } calls { Either.Right(webSocketOn) }
            everySuspend { sessionRepository.updatePersistentWebSocketStatus(any(), any()) } calls { (_: UserId, enabled: Boolean) ->
                events += "websocket"
                webSocketOn = enabled
                Either.Right(Unit)
            }
        }

        fun now(): Instant = clock.now()

        fun withCurrentClientId(clientId: ClientId?) = apply {
            everySuspend { clientRepository.observeCurrentClientId() } returns flowOf(clientId)
        }

        fun withRegisterTokenResult(result: Either<NetworkFailure, Unit>) = apply {
            registerResult = result
        }

        fun withUpdateFirebaseTokenFlag(value: Boolean) = apply {
            dao.values.value = dao.values.value + (SHOULD_UPDATE_FIREBASE_TOKEN_KEY to value.toString())
        }

        /** What an older version left behind: registration flag cleared, server marked unsupported, no window. */
        fun withLegacyOptOut() = apply {
            withUpdateFirebaseTokenFlag(false)
            dao.values.value = dao.values.value - NATIVE_PUSH_LEGACY_RECOVERY_DONE_KEY
            server.supported = false
        }

        fun withRetryWindow(retryAfter: Instant?, backoff: Duration?) = apply {
            var values = dao.values.value - NATIVE_PUSH_RETRY_AFTER_KEY - NATIVE_PUSH_RETRY_BACKOFF_KEY
            retryAfter?.let { values = values + (NATIVE_PUSH_RETRY_AFTER_KEY to it.toEpochMilliseconds().toString()) }
            backoff?.let { values = values + (NATIVE_PUSH_RETRY_BACKOFF_KEY to it.inWholeMilliseconds.toString()) }
            dao.values.value = values
        }

        fun withNotificationToken(result: Either<StorageFailure, NotificationToken>) = apply {
            when (result) {
                is Either.Right -> { tokenResult = null; currentToken = result.value }
                is Either.Left -> tokenResult = result
            }
        }

        /** Holds the next registration request open until the returned gate completes. */
        fun blockNextRegistration(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gate = it }

        /** What SaveNotificationTokenUseCase does: persist the token, then mark this account. */
        suspend fun refreshToken(token: String) {
            tokenResult = null
            currentToken = NotificationToken(token, MOCK_TRANSPORT, MOCK_APP_ID)
            pushTokens.allowNativePushRetryNow()
            pushTokens.setUpdateFirebaseTokenFlag(true)
            pushTokens.markNotificationTokenRefreshed()
        }

        fun start(testScope: TestScope) {
            job = testScope.backgroundScope.launch { pushTokenUpdater.monitorTokenChanges() }
            testScope.runCurrent()
        }

        fun stop() {
            job?.cancel()
        }
    }
}
