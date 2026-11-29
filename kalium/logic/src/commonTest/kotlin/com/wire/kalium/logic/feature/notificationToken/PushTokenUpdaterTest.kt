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
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.INITIAL_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.MAX_APP_NOT_FOUND_BACKOFF
import com.wire.kalium.logic.feature.notificationToken.PushTokenUpdater.Companion.nextAppNotFoundBackoff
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
        assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
    }

    @Test
    fun givenFBTokenIsNotUpdatedButThereIsNoClientYet_thenNothingHappen() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(null)
        arrangement.start(this)

        verify(VerifyMode.not) { arrangement.notificationTokenRepository.getNotificationToken() }
        assertEquals(0, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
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
        assertEquals(listOf(false), arrangement.pushTokens.flagWrites)
        assertNull(arrangement.pushTokens.retryAfter.value)
        assertNull(arrangement.pushTokens.backoff)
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
        assertEquals(arrangement.now() + INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.pushTokens.retryAfter.value)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.pushTokens.backoff)
        // Not permanent: the pending registration stays scheduled and no global "unsupported" is stored.
        assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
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
        assertNull(arrangement.pushTokens.retryAfter.value)
    }

    @Test
    fun givenRepeatedAppNotFound_thenOneAttemptPerWindowAndBackoffGrows() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals(1, arrangement.registerCalls)
        assertEquals(1.days, arrangement.pushTokens.backoff)

        advanceTimeBy(1.days + 1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)
        assertEquals(2.days, arrangement.pushTokens.backoff)

        advanceTimeBy(1.days)
        runCurrent()
        assertEquals(2, arrangement.registerCalls)

        advanceTimeBy(1.days)
        runCurrent()
        assertEquals(3, arrangement.registerCalls)
        assertEquals(4.days, arrangement.pushTokens.backoff)
    }

    @Test
    fun givenExpiredWindowAtAppStart_thenOneAttemptRightAway() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START - 1.milliseconds, backoff = 4.days)
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(MAX_APP_NOT_FOUND_BACKOFF, arrangement.pushTokens.backoff)
        assertEquals(arrangement.now() + MAX_APP_NOT_FOUND_BACKOFF, arrangement.pushTokens.retryAfter.value)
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
            assertNull(arrangement.pushTokens.retryAfter.value)
            assertNull(arrangement.pushTokens.backoff)
            assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
            verifySuspend(VerifyMode.not) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any()) }
            arrangement.stop()
        }
    }

    @Test
    fun givenLegacyPermanentOptOutWithoutWindow_thenOneRetryAndSuccessMarksSupported() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withUpdateFirebaseTokenFlag(false)
            .withServerNativePushEnabled(false)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(listOf(true, false), arrangement.pushTokens.flagWrites)
        verifySuspend(VerifyMode.exactly(1)) { arrangement.sessionRepository.setNativePushSupportedByServer(MOCK_USER_ID, true) }
    }

    @Test
    fun givenLegacyOptOutAndAppNotFoundAgain_thenRetryWindowIsStored() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withUpdateFirebaseTokenFlag(false)
            .withServerNativePushEnabled(false)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)

        assertEquals(1, arrangement.registerCalls)
        assertEquals(INITIAL_APP_NOT_FOUND_BACKOFF, arrangement.pushTokens.backoff)
        verifySuspend(VerifyMode.not) { arrangement.sessionRepository.setNativePushSupportedByServer(any(), any()) }
    }

    @Test
    fun givenServerUnsupportedButWindowPending_thenNoExtraRetryIsScheduled() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withUpdateFirebaseTokenFlag(false)
            .withServerNativePushEnabled(false)
            .withRetryWindow(retryAfter = START + 1.days, backoff = 1.days)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(0, arrangement.registerCalls)
        assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
    }

    @Test
    fun givenPendingRetryWindow_whenTokenIsRefreshed_thenAttemptRightAwayAndBackoffKeepsGrowing() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRetryWindow(retryAfter = START + 3.days, backoff = 2.days)
            .withRegisterTokenResult(APP_NOT_FOUND)
        arrangement.start(this)
        assertEquals(0, arrangement.registerCalls)

        // What SaveNotificationTokenUseCase does for every account on a token refresh.
        arrangement.pushTokens.allowNativePushRetryNow()
        arrangement.pushTokens.setUpdateFirebaseTokenFlag(true)
        runCurrent()

        assertEquals(1, arrangement.registerCalls)
        assertEquals(4.days, arrangement.pushTokens.backoff)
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
            assertEquals(listOf(false), arrangement.pushTokens.flagWrites)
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
    fun failedRegistrationStaysPendingAndRetriesWhenMonitoringRestarts() = runTest {
        val arrangement = Arrangement(testScheduler)
            .withCurrentClientId(ClientId(MOCK_CLIENT_ID))
            .withRegisterTokenResult(Either.Left(serverMiscommunicationFailure(code = 503, label = "unavailable")))
        arrangement.start(this)
        assertEquals(emptyList(), arrangement.pushTokens.flagWrites)
        arrangement.stop()

        arrangement.withRegisterTokenResult(Either.Right(Unit))
        arrangement.start(this)

        assertEquals(2, arrangement.registerCalls)
        assertEquals(listOf(false), arrangement.pushTokens.flagWrites)
    }

    companion object {
        private const val MOCK_TOKEN = "7239"
        private const val MOCK_TRANSPORT = "GCM"
        private const val MOCK_APP_ID = "applicationId"
        private const val MOCK_CLIENT_ID = "clientId"
        private val MOCK_USER_ID = UserId("self", "wire.com")
        private val START = Instant.fromEpochMilliseconds(1_800_000_000_000)
        private val APP_NOT_FOUND = Either.Left(serverMiscommunicationFailure(code = 404, label = "app-not-found"))
    }

    private class FakePushTokenRepository(private val events: MutableList<String>) : PushTokenRepository {
        val updateFlag = MutableStateFlow(true)
        val retryAfter = MutableStateFlow<Instant?>(null)
        var backoff: Duration? = null
        val flagWrites = mutableListOf<Boolean>()

        override fun observeUpdateFirebaseTokenFlag(): Flow<Boolean> = updateFlag

        override suspend fun setUpdateFirebaseTokenFlag(shouldUpdate: Boolean): Either<StorageFailure, Unit> {
            flagWrites += shouldUpdate
            updateFlag.value = shouldUpdate
            return Either.Right(Unit)
        }

        override fun observeNativePushRetryAfter(): Flow<Instant?> = retryAfter

        override suspend fun getNativePushRetryBackoff(): Either<StorageFailure, Duration?> = Either.Right(backoff)

        override suspend fun setNativePushRetryWindow(retryAfter: Instant, backoff: Duration): Either<StorageFailure, Unit> {
            events += "window"
            this.backoff = backoff
            this.retryAfter.value = retryAfter
            return Either.Right(Unit)
        }

        override suspend fun allowNativePushRetryNow(): Either<StorageFailure, Unit> {
            retryAfter.value = null
            return Either.Right(Unit)
        }

        override suspend fun clearNativePushRetryWindow(): Either<StorageFailure, Unit> {
            retryAfter.value = null
            backoff = null
            return Either.Right(Unit)
        }
    }

    private class Arrangement(private val scheduler: TestCoroutineScheduler) {
        val events = mutableListOf<String>()
        val clientRepository: ClientRepository = mock(mode = MockMode.autoUnit)
        val notificationTokenRepository: NotificationTokenRepository = mock(mode = MockMode.autoUnit)
        val pushTokens = FakePushTokenRepository(events)
        val sessionRepository: SessionRepository = mock(mode = MockMode.autoUnit)
        var registerCalls = 0
            private set
        private var registerResult: Either<NetworkFailure, Unit> = Either.Right(Unit)
        private var job: kotlinx.coroutines.Job? = null

        private val clock = object : Clock {
            override fun now(): Instant = START + scheduler.currentTime.milliseconds
        }

        private val pushTokenUpdater = PushTokenUpdater(
            clientRepository,
            notificationTokenRepository,
            pushTokens,
            sessionRepository,
            MOCK_USER_ID,
            clock,
        )

        init {
            withNotificationToken(Either.Right(NotificationToken(MOCK_TOKEN, MOCK_TRANSPORT, MOCK_APP_ID)))
            withServerNativePushEnabled(true)
            everySuspend { clientRepository.registerToken(any(), any(), any(), any()) } calls {
                registerCalls++
                registerResult
            }
            everySuspend { sessionRepository.setNativePushSupportedByServer(any(), any()) } returns Either.Right(Unit)
            everySuspend { sessionRepository.updatePersistentWebSocketStatus(any(), any()) } calls {
                events += "websocket"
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
            pushTokens.updateFlag.value = value
        }

        fun withRetryWindow(retryAfter: Instant?, backoff: Duration?) = apply {
            pushTokens.retryAfter.value = retryAfter
            pushTokens.backoff = backoff
        }

        fun withServerNativePushEnabled(enabled: Boolean) = apply {
            everySuspend { sessionRepository.isNativePushSupportedByServer(any()) } returns Either.Right(enabled)
        }

        fun withNotificationToken(result: Either<StorageFailure, NotificationToken>) = apply {
            every { notificationTokenRepository.getNotificationToken() } returns result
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
