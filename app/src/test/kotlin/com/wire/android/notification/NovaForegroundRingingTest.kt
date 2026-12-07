/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.android.notification

import android.app.NotificationManager
import android.media.AudioManager
import com.wire.android.calling.telecom.NovaTelecom
import com.wire.android.config.TestDispatcherProvider
import com.wire.android.framework.TestUser
import com.wire.android.ui.calling.NovaAutoRing
import com.wire.android.ui.home.appLock.LockCodeTimeManager
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.GetNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import com.wire.kalium.logic.feature.call.usecase.ObserveActiveCallsUseCase
import com.wire.kalium.logic.feature.session.CurrentSessionResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class NovaForegroundRingingTest {

    // The cases are passed by name only: the decision types are internal and must not appear in public signatures.
    @ParameterizedTest(name = "{0}")
    @MethodSource("decisionCaseNames")
    fun `the decision opens the ringing screen only for a new ringing attempt in a focused Nova window`(caseName: String) {
        val (input, expected) = DECISION_CASES.getValue(caseName)
        assertEquals(expected, novaForegroundRingDecision(input))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ringCaseNames")
    fun `the screen opens only where the call notification would ring`(caseName: String) {
        val (state, expected) = RING_CASES.getValue(caseName)
        assertEquals(expected, novaWouldCallNotificationRing(state))
    }

    // Point 5 - one attempt, one start; reserved first, opened once shown

    @Test
    fun `a ringing attempt opens its ringing screen exactly once`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()

        assertTrue(ringing.maybeOpen(arrangement.request()))
        // Posted again while the start is reserved: no second start.
        assertFalse(ringing.maybeOpen(arrangement.request()))
        ringing.onRingingScreenShown(USER, CONVERSATION)
        ringing.onRingingScreenLeft()
        // Brought back after leaving the screen, also with a new occurrence of the same Kalium attempt: no reopen.
        assertFalse(ringing.maybeOpen(arrangement.request()))
        assertFalse(ringing.maybeOpen(arrangement.request(occurrence = 2L)))

        assertEquals(1, arrangement.launcher.opened.size)
    }

    @Test
    fun `the occurrence and the later Kalium attempt id are the same attempt`() = runTest {
        val arrangement = Arrangement()
        arrangement.endInfo = endInfo(attemptId = null)
        val ringing = arrangement.arrange()

        assertTrue(ringing.maybeOpen(arrangement.request(occurrence = 7L)))
        ringing.onRingingScreenShown(USER, CONVERSATION)
        ringing.onRingingScreenLeft()
        arrangement.endInfo = endInfo(attemptId = "attempt-1")

        assertFalse(ringing.maybeOpen(arrangement.request(occurrence = 7L)))
        assertEquals(1, arrangement.launcher.opened.size)
    }

    @Test
    fun `a new attempt after the call stopped ringing opens the ringing screen again`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        ringing.onRingingScreenShown(USER, CONVERSATION)
        ringing.onRingingScreenLeft()

        ringing.onCallStoppedRinging(USER, CONVERSATION)
        arrangement.endInfo = endInfo(attemptId = "attempt-2")

        assertTrue(ringing.maybeOpen(arrangement.request(occurrence = 2L)))
        assertEquals("attempt-2", arrangement.launcher.opened.last().attemptId)
    }

    @Test
    fun `a failed start releases the reservation`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        arrangement.launcher.failure = IllegalStateException("blocked")
        assertFalse(ringing.maybeOpen(arrangement.request()))

        arrangement.launcher.failure = null
        assertTrue(ringing.maybeOpen(arrangement.request()))
    }

    @Test
    fun `a start that never showed is released after the timeout`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))

        arrangement.environment.clock += NovaForegroundRinging.RESERVATION_TIMEOUT_MS
        assertFalse(ringing.maybeOpen(arrangement.request()))
        arrangement.environment.clock += 1
        assertTrue(ringing.maybeOpen(arrangement.request()))
    }

    @Test
    fun `a blocked post does not use up the attempt`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        arrangement.environment.locked = true
        assertFalse(ringing.maybeOpen(arrangement.request()))

        arrangement.environment.locked = false
        assertTrue(ringing.maybeOpen(arrangement.request()))
    }

    // Points 2 and 4 - the received intent is checked before anything is shown

    @Test
    fun `the ringing screen accepts its own live reservation`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        val start = arrangement.launcher.opened.single()

        assertTrue(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
    }

    @Test
    fun `an account switch after the start drops the automatic ringing screen`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        val start = arrangement.launcher.opened.single()

        arrangement.environment.account = OTHER_USER

        assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
        // Released: the token stays invalid, also after switching back.
        arrangement.environment.account = USER
        assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
    }

    @Test
    fun `a late start for a call that no longer rings is dropped`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        var stillRinging = true
        assertTrue(ringing.maybeOpen(arrangement.request(stillRinging = { stillRinging })))
        val start = arrangement.launcher.opened.single()

        stillRinging = false

        assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
    }

    @Test
    fun `a late start for a replaced or ended attempt is dropped`() = runTest {
        listOf(endInfo(attemptId = "attempt-2"), endInfo(status = CallStatus.MISSED), null).forEach { later ->
            val arrangement = Arrangement()
            val ringing = arrangement.arrange()
            assertTrue(ringing.maybeOpen(arrangement.request()))
            val start = arrangement.launcher.opened.single()

            arrangement.endInfo = later

            assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
        }
    }

    @Test
    fun `an unknown or foreign token is dropped`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        val start = arrangement.launcher.opened.single()

        assertFalse(ringing.acceptAutoOpen("unknown", USER, CONVERSATION, start.attemptId))
        assertFalse(ringing.acceptAutoOpen(start.token, USER, OTHER_CONVERSATION, start.attemptId))
    }

    @Test
    fun `an expired token is dropped`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        val start = arrangement.launcher.opened.single()

        arrangement.environment.clock += NovaForegroundRinging.RESERVATION_TIMEOUT_MS + 1
        assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
    }

    @Test
    fun `an account switch before the start keeps the old behaviour`() = runTest {
        val cached = Arrangement()
        cached.environment.account = OTHER_USER
        assertFalse(cached.arrange().maybeOpen(cached.request()))

        val fresh = Arrangement()
        fresh.currentSession = CurrentSessionResult.Success(AccountInfo.Valid(OTHER_USER))
        assertFalse(fresh.arrange().maybeOpen(fresh.request()))

        assertTrue(cached.launcher.opened.isEmpty() && fresh.launcher.opened.isEmpty())
    }

    // Point 1 - only a focused Nova window

    @Test
    fun `background, a window without focus or a locked device keep the old behaviour`() = runTest {
        val cases: List<(FakeEnvironment) -> Unit> = listOf(
            { it.visible = false },
            { it.focused = false },
            { it.locked = true },
            { it.appLocked = true },
        )
        cases.forEach { change ->
            val arrangement = Arrangement()
            change(arrangement.environment)
            assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
            assertTrue(arrangement.launcher.opened.isEmpty())
        }
    }

    // Point 6 - other calls, also across accounts, Telecom and shown ringing screens

    @Test
    fun `an ongoing or outgoing call on any account keeps the old behaviour`() = runTest {
        listOf(USER, OTHER_USER).forEach { account ->
            listOf(CallStatus.STARTED, CallStatus.ANSWERED, CallStatus.ESTABLISHED).forEach { status ->
                val arrangement = Arrangement()
                arrangement.activeCalls[account] = listOf(call(OTHER_CONVERSATION, status))
                assertFalse(arrangement.arrange().maybeOpen(arrangement.request()), "$account $status")
            }
        }
    }

    @Test
    fun `the same conversation on another account is another call`() = runTest {
        val arrangement = Arrangement()
        arrangement.activeCalls[OTHER_USER] = listOf(call(CONVERSATION, CallStatus.ESTABLISHED))
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
    }

    @Test
    fun `a joinable group call does not block the ringing screen`() = runTest {
        val arrangement = Arrangement()
        arrangement.activeCalls[OTHER_USER] = listOf(call(OTHER_CONVERSATION, CallStatus.STILL_ONGOING))
        assertTrue(arrangement.arrange().maybeOpen(arrangement.request()))
    }

    @Test
    fun `read errors keep the old behaviour`() = runTest {
        val attemptError = Arrangement()
        every { attemptError.coreLogic.getSessionScope(USER).calls.getNovaCallEndInfo } throws IllegalStateException("db")
        assertFalse(attemptError.arrange().maybeOpen(attemptError.request()))

        val accountsError = Arrangement()
        coEvery { accountsError.coreLogic.getGlobalScope().observeValidAccounts() } throws IllegalStateException("db")
        assertFalse(accountsError.arrange().maybeOpen(accountsError.request()))
    }

    @Test
    fun `a Telecom call, a system call or a call screen in front keep the old behaviour`() = runTest {
        val cases: List<(FakeEnvironment) -> Unit> = listOf(
            { it.telecomOtherCall = true },
            { it.systemInCall = true },
            { it.callScreenInFront = true },
        )
        cases.forEach { change ->
            val arrangement = Arrangement()
            change(arrangement.environment)
            assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
        }
    }

    @Test
    fun `a ringing screen opened by hand counts as shown`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        ringing.onRingingScreenShown(USER, CONVERSATION)
        ringing.onRingingScreenLeft()

        assertFalse(ringing.maybeOpen(arrangement.request()))
        assertTrue(arrangement.launcher.opened.isEmpty())
    }

    @Test
    fun `a second ringing call never replaces a shown or starting ringing screen`() = runTest {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        val bothRinging = setOf(KEY, OTHER_KEY)

        assertTrue(ringing.maybeOpen(arrangement.request(ringing = bothRinging)))
        // While the first start is only reserved.
        assertFalse(ringing.maybeOpen(arrangement.request(conversation = OTHER_CONVERSATION, ringing = bothRinging)))
        // While the first ringing screen is shown.
        ringing.onRingingScreenShown(USER, CONVERSATION)
        assertFalse(ringing.maybeOpen(arrangement.request(conversation = OTHER_CONVERSATION, ringing = bothRinging)))
        // Once that screen left, the other call may open its own.
        ringing.onRingingScreenLeft()
        assertTrue(ringing.maybeOpen(arrangement.request(conversation = OTHER_CONVERSATION, ringing = bothRinging)))
    }

    // Point 3 - only where the notification would ring

    @Test
    fun `a silenced call keeps the old behaviour`() = runTest {
        val arrangement = Arrangement()
        arrangement.environment.wouldRing = false
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
    }

    @Test
    fun `a call that left the incoming list or is not incoming in Kalium never opens`() = runTest {
        val leftList = Arrangement()
        assertFalse(leftList.arrange().maybeOpen(leftList.request(stillRinging = { false })))

        listOf(CallStatus.ANSWERED, CallStatus.REJECTED, CallStatus.MISSED, CallStatus.CLOSED).forEach { status ->
            val arrangement = Arrangement()
            arrangement.endInfo = endInfo(status = status)
            assertFalse(arrangement.arrange().maybeOpen(arrangement.request()), status.name)
        }
    }

    @Test
    fun `a call of another account never opens`() = runTest {
        val arrangement = Arrangement()
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request(currentSession = false)))
    }

    // Round 3 - checks on receipt and right before the first frame

    @Test
    fun `the Nova app lock or the device lock on receipt drop the automatic ringing screen`() = runTest {
        val cases: List<(FakeEnvironment) -> Unit> = listOf({ it.appLocked = true }, { it.locked = true })
        cases.forEach { change ->
            val arrangement = Arrangement()
            val ringing = arrangement.arrange()
            assertTrue(ringing.maybeOpen(arrangement.request()))
            val start = arrangement.launcher.opened.single()

            change(arrangement.environment)

            assertFalse(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
        }
    }

    @Test
    fun `the checked attempt passes the check right before showing`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        assertTrue(ringing.verifyAutoBeforeShowing(auto, firstShow = true))
        assertTrue(arrangement.launcher.opened.size == 1)
    }

    @Test
    fun `the check right before showing closes the screen for every blocking reason`() = runTest {
        val changes: Map<String, (Arrangement) -> Unit> = mapOf(
            "cached account" to { it.environment.account = OTHER_USER },
            "fresh account" to { it.currentSession = CurrentSessionResult.Success(AccountInfo.Valid(OTHER_USER)) },
            "Nova app lock" to { it.environment.appLocked = true },
            "device lock" to { it.environment.locked = true },
            "replaced attempt" to { it.endInfo = endInfo(attemptId = "attempt-2") },
            "ended attempt" to { it.endInfo = endInfo(status = CallStatus.CLOSED) },
            "silenced" to { it.environment.wouldRing = false },
            "Telecom call" to { it.environment.telecomOtherCall = true },
            "system call" to { it.environment.systemInCall = true },
            "other call" to { it.activeCalls[OTHER_USER] = listOf(call(OTHER_CONVERSATION, CallStatus.ESTABLISHED)) },
        )
        changes.forEach { (name, change) ->
            val (arrangement, ringing, auto) = acceptedAutoRing()
            change(arrangement)
            assertFalse(ringing.verifyAutoBeforeShowing(auto, firstShow = true), name)
            // The reservation is released: the token is gone.
            assertFalse(ringing.acceptAutoOpen(auto.token!!, USER, CONVERSATION, auto.attemptId), name)
        }
    }

    @Test
    fun `a recreated automatic ringing screen is checked again, also for the device lock`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        val recreated = auto.copy(token = null)
        assertTrue(ringing.verifyAutoBeforeShowing(recreated, firstShow = false))

        arrangement.environment.locked = true
        assertFalse(ringing.verifyAutoBeforeShowing(recreated, firstShow = false))
        arrangement.environment.locked = false
        arrangement.environment.appLocked = true
        assertFalse(ringing.verifyAutoBeforeShowing(recreated, firstShow = false))
        arrangement.environment.appLocked = false
        arrangement.environment.account = OTHER_USER
        assertFalse(ringing.verifyAutoBeforeShowing(recreated, firstShow = false))
        arrangement.environment.account = USER
        arrangement.endInfo = endInfo(attemptId = "attempt-2")
        assertFalse(ringing.verifyAutoBeforeShowing(recreated, firstShow = false))
    }

    @Test
    fun `a reservation older than the timeout is not released for showing`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        assertTrue(ringing.reservationRemainingMs(auto.token!!) == NovaForegroundRinging.RESERVATION_TIMEOUT_MS)

        arrangement.environment.clock += NovaForegroundRinging.RESERVATION_TIMEOUT_MS + 1

        assertTrue(ringing.reservationRemainingMs(auto.token!!) == null)
        assertFalse(ringing.verifyAutoBeforeShowing(auto, firstShow = true))
    }

    @Test
    fun `the remaining reservation time shrinks and ends with the release`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        arrangement.environment.clock += 1_500L
        assertTrue(ringing.reservationRemainingMs(auto.token!!) == NovaForegroundRinging.RESERVATION_TIMEOUT_MS - 1_500L)

        ringing.onAutoRingingFrameShown(auto)

        assertTrue(ringing.reservationRemainingMs(auto.token!!) == null)
    }

    @Test
    fun `only the checked attempt counts as shown with the first frame`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        // A new attempt rings in the same conversation between receipt and the first frame.
        arrangement.endInfo = endInfo(attemptId = "attempt-2")

        ringing.onAutoRingingFrameShown(auto)

        // The checked attempt is done.
        arrangement.endInfo = endInfo(attemptId = "attempt-1")
        assertFalse(ringing.maybeOpen(arrangement.request(occurrence = 1L)))
        // The new attempt was not marked: it may still open its own ringing screen.
        arrangement.endInfo = endInfo(attemptId = "attempt-2")
        assertTrue(ringing.maybeOpen(arrangement.request(occurrence = 2L)))
        assertEquals("attempt-2", arrangement.launcher.opened.last().attemptId)
    }

    @Test
    fun `an automatic ringing screen in front blocks other automatic ringing screens`() = runTest {
        val (arrangement, ringing, auto) = acceptedAutoRing()
        ringing.onAutoRingingFrameShown(auto)
        ringing.onAutoRingingScreenInFront(USER, CONVERSATION)

        assertFalse(
            ringing.maybeOpen(arrangement.request(conversation = OTHER_CONVERSATION, ringing = setOf(KEY, OTHER_KEY)))
        )
    }

    @Test
    fun `an account change while the automatic ringing screen is shown closes it`() = runTest {
        val arrangement = Arrangement()
        every { arrangement.coreLogic.getGlobalScope().session.currentSessionFlow() } returns flowOf(
            CurrentSessionResult.Success(AccountInfo.Valid(USER)),
            CurrentSessionResult.Success(AccountInfo.Valid(OTHER_USER)),
        )
        // Returns (so the screen closes) once the account is another one.
        arrangement.arrange().awaitAccountChange(USER)

        val unreadable = Arrangement()
        every { unreadable.coreLogic.getGlobalScope().session.currentSessionFlow() } throws IllegalStateException("db")
        unreadable.arrange().awaitAccountChange(USER)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("showCaseNames")
    fun `the show check lists every blocking reason`(caseName: String) {
        val (state, expected) = SHOW_CASES.getValue(caseName)
        assertEquals(expected, novaAutoShowBlockers(state))
    }

    private suspend fun acceptedAutoRing(): Triple<Arrangement, NovaForegroundRinging, NovaAutoRing> {
        val arrangement = Arrangement()
        val ringing = arrangement.arrange()
        assertTrue(ringing.maybeOpen(arrangement.request()))
        val start = arrangement.launcher.opened.single()
        assertTrue(ringing.acceptAutoOpen(start.token, USER, CONVERSATION, start.attemptId))
        return Triple(arrangement, ringing, NovaAutoRing(USER, CONVERSATION, start.attemptId, start.token))
    }

    private class FakeEnvironment : NovaForegroundRingEnvironment {
        var visible = true
        var focused = true
        var callScreenInFront = false
        var locked = false
        var appLocked = false
        var systemInCall = false
        var telecomOtherCall = false
        var wouldRing = true
        var account: UserId? = USER
        var clock = 1_000L

        override fun isAppVisible() = visible
        override fun isNovaWindowFocused() = focused
        override fun isCallScreenInFront() = callScreenInFront
        override fun isDeviceLocked() = locked
        override fun isNovaAppLocked() = appLocked
        override fun isSystemInCall() = systemInCall
        override fun hasOtherTelecomCall(callKey: String) = telecomOtherCall
        override fun wouldIncomingCallRing(channelId: String) = wouldRing
        override fun currentAccount() = account
        override fun now() = clock
    }

    private class Start(val token: String, val attemptId: String?)

    private class FakeLauncher : NovaIncomingScreenLauncher {
        val opened = mutableListOf<Start>()
        var failure: Throwable? = null

        override fun open(userId: String, conversationId: String, token: String, attemptId: String?) {
            failure?.let { throw it }
            opened += Start(token, attemptId)
        }
    }

    private inner class Arrangement {
        val environment = FakeEnvironment()
        val launcher = FakeLauncher()
        val coreLogic = mockk<CoreLogic>()
        var endInfo: NovaCallEndInfo? = endInfo()
        val activeCalls = mutableMapOf<UserId, List<Call>>(USER to listOf(call(CONVERSATION)), OTHER_USER to emptyList())
        var currentSession: CurrentSessionResult = CurrentSessionResult.Success(AccountInfo.Valid(USER))

        init {
            coEvery { coreLogic.getGlobalScope().session.currentSession() } answers { currentSession }
            coEvery { coreLogic.getGlobalScope().observeValidAccounts() } returns flowOf(
                listOf(TestUser.SELF_USER.copy(id = USER) to null, TestUser.SELF_USER.copy(id = OTHER_USER) to null)
            )
            listOf(USER, OTHER_USER).forEach { account ->
                every { coreLogic.getSessionScope(account).calls.getNovaCallEndInfo } returns
                        GetNovaCallEndInfoUseCase { _, _ -> endInfo }
                every { coreLogic.getSessionScope(account).calls.observeActiveCalls } returns object : ObserveActiveCallsUseCase {
                    override fun invoke(): Flow<List<Call>> = flowOf(activeCalls[account].orEmpty())
                }
            }
        }

        fun request(
            conversation: ConversationId = CONVERSATION,
            occurrence: Long = 1L,
            currentSession: Boolean = true,
            stillRinging: () -> Boolean = { true },
            ringing: Set<String> = setOf(NovaTelecom.key(USER.toString(), conversation.toString())),
        ) = NovaForegroundRingRequest(
            userId = USER,
            conversationId = conversation,
            occurrence = occurrence,
            isCurrentSession = currentSession,
            channelId = "incoming",
            isStillRinging = stillRinging,
            ringingCallKeys = { ringing },
        )

        fun arrange() = NovaForegroundRinging(
            context = mockk(relaxed = true),
            currentScreenManager = mockk(relaxed = true),
            focusedActivityTracker = mockk(relaxed = true),
            lockCodeTimeManager = lazy { mockk<LockCodeTimeManager>(relaxed = true) },
            dispatcherProvider = TestDispatcherProvider(),
            coreLogic = coreLogic,
            environment = environment,
            launcher = launcher,
        )
    }

    companion object {
        private val USER = UserId("user", "domain")
        private val OTHER_USER = UserId("other-user", "domain")
        private val CONVERSATION = ConversationId("conversation", "domain")
        private val OTHER_CONVERSATION = ConversationId("other-conversation", "domain")
        private val KEY = NovaTelecom.key(USER.toString(), CONVERSATION.toString())
        private val OTHER_KEY = NovaTelecom.key(USER.toString(), OTHER_CONVERSATION.toString())

        private fun endInfo(attemptId: String? = "attempt-1", status: CallStatus = CallStatus.INCOMING) = NovaCallEndInfo(
            attemptId = attemptId,
            conversationType = Conversation.Type.OneOnOne,
            callStatus = status,
            callerId = UserId("caller", "domain"),
            establishedTime = null,
            endCause = null,
            localEnd = false,
            endedTime = null,
            answeredElsewhere = false,
            storedAsMissed = false,
        )

        private fun call(conversationId: ConversationId, status: CallStatus = CallStatus.INCOMING) = Call(
            conversationId = conversationId,
            status = status,
            isMuted = false,
            isCameraOn = false,
            isCbrEnabled = false,
            callerId = UserId("caller", "domain"),
            conversationName = null,
            conversationType = Conversation.Type.OneOnOne,
            callerName = null,
            callerTeamName = null,
        )

        private val OPEN_INPUT = NovaForegroundRingInput(
            isCurrentSession = true,
            isAppVisible = true,
            isWindowFocused = true,
            isDeviceLocked = false,
            isAppLocked = false,
            isStateKnown = true,
            isStillRinging = true,
            attemptStatus = CallStatus.INCOMING,
            attemptAlreadyOpened = false,
            otherCallOngoing = false,
            wouldNotificationRing = true,
        )

        private val DECISION_CASES: Map<String, Pair<NovaForegroundRingInput, NovaForegroundRingDecision>> = mapOf(
            "focused foreground ringing call" to (OPEN_INPUT to NovaForegroundRingDecision.OPEN),
            "other account" to (OPEN_INPUT.copy(isCurrentSession = false) to NovaForegroundRingDecision.OTHER_ACCOUNT),
            "app in background" to (OPEN_INPUT.copy(isAppVisible = false) to NovaForegroundRingDecision.NOT_VISIBLE),
            "window without focus" to (OPEN_INPUT.copy(isWindowFocused = false) to NovaForegroundRingDecision.NOT_FOCUSED),
            "device locked" to (OPEN_INPUT.copy(isDeviceLocked = true) to NovaForegroundRingDecision.LOCKED),
            "Nova app lock" to (OPEN_INPUT.copy(isAppLocked = true) to NovaForegroundRingDecision.APP_LOCKED),
            "state unknown" to (OPEN_INPUT.copy(isStateKnown = false) to NovaForegroundRingDecision.UNKNOWN_STATE),
            "left incoming list" to (OPEN_INPUT.copy(isStillRinging = false) to NovaForegroundRingDecision.NOT_RINGING),
            "no Kalium entry" to (OPEN_INPUT.copy(attemptStatus = null) to NovaForegroundRingDecision.NOT_RINGING),
            "answered" to (OPEN_INPUT.copy(attemptStatus = CallStatus.ANSWERED) to NovaForegroundRingDecision.NOT_RINGING),
            "declined" to (OPEN_INPUT.copy(attemptStatus = CallStatus.REJECTED) to NovaForegroundRingDecision.NOT_RINGING),
            "missed" to (OPEN_INPUT.copy(attemptStatus = CallStatus.MISSED) to NovaForegroundRingDecision.NOT_RINGING),
            "already opened" to (OPEN_INPUT.copy(attemptAlreadyOpened = true) to NovaForegroundRingDecision.ALREADY_OPENED),
            "other call ongoing" to (OPEN_INPUT.copy(otherCallOngoing = true) to NovaForegroundRingDecision.OTHER_CALL),
            "would not ring" to (OPEN_INPUT.copy(wouldNotificationRing = false) to NovaForegroundRingDecision.SILENCED),
        )

        private val RINGING = NovaRingState(
            notificationsEnabled = true,
            channelImportance = NotificationManager.IMPORTANCE_HIGH,
            channelHasSound = true,
            channelGroupBlocked = false,
            ringerMode = AudioManager.RINGER_MODE_NORMAL,
            streamVolume = 5,
            channelBypassesDnd = false,
            interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
            dndAllowsCallsFromAnyone = false,
        )
        private val PRIORITY = RINGING.copy(interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        private val TOTAL_SILENCE = RINGING.copy(
            interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
            channelBypassesDnd = true,
            dndAllowsCallsFromAnyone = true,
        )
        private val ALARMS_ONLY = TOTAL_SILENCE.copy(interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS)

        private val RING_CASES: Map<String, Pair<NovaRingState, Boolean>> = mapOf(
            "no do not disturb" to (RINGING to true),
            "channel default importance" to (RINGING.copy(channelImportance = NotificationManager.IMPORTANCE_DEFAULT) to true),
            "notifications off" to (RINGING.copy(notificationsEnabled = false) to false),
            "channel low importance" to (RINGING.copy(channelImportance = NotificationManager.IMPORTANCE_LOW) to false),
            "channel without sound" to (RINGING.copy(channelHasSound = false) to false),
            "channel group blocked" to (RINGING.copy(channelGroupBlocked = true) to false),
            "ringer silent" to (RINGING.copy(ringerMode = AudioManager.RINGER_MODE_SILENT) to false),
            "ringer vibrate" to (RINGING.copy(ringerMode = AudioManager.RINGER_MODE_VIBRATE) to false),
            "ring volume zero" to (RINGING.copy(streamVolume = 0) to false),
            "filter unknown" to (RINGING.copy(interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN) to false),
            "priority blocks" to (PRIORITY to false),
            "priority with channel bypass" to (PRIORITY.copy(channelBypassesDnd = true) to true),
            "priority with calls from anyone" to (PRIORITY.copy(dndAllowsCallsFromAnyone = true) to true),
            "total silence" to (TOTAL_SILENCE to false),
            "alarms only" to (ALARMS_ONLY to false),
        )

        private val SHOWABLE = NovaAutoShowState(
            isCurrentAccount = true,
            isAppLocked = false,
            isDeviceLocked = false,
            isReservationValid = true,
            isSameAttemptRinging = true,
            isSilenced = false,
            hasOtherCall = false,
        )

        private val SHOW_CASES: Map<String, Pair<NovaAutoShowState, List<String>>> = mapOf(
            "may show" to (SHOWABLE to emptyList()),
            "other account" to (SHOWABLE.copy(isCurrentAccount = false) to listOf("OTHER_ACCOUNT")),
            "Nova app lock" to (SHOWABLE.copy(isAppLocked = true) to listOf("APP_LOCKED")),
            "device lock" to (SHOWABLE.copy(isDeviceLocked = true) to listOf("LOCKED")),
            "expired reservation" to (SHOWABLE.copy(isReservationValid = false) to listOf("EXPIRED")),
            "not the checked attempt" to (SHOWABLE.copy(isSameAttemptRinging = false) to listOf("NOT_RINGING")),
            "silenced" to (SHOWABLE.copy(isSilenced = true) to listOf("SILENCED")),
            "other call" to (SHOWABLE.copy(hasOtherCall = true) to listOf("OTHER_CALL")),
            "several reasons" to (
                SHOWABLE.copy(isCurrentAccount = false, hasOtherCall = true) to listOf("OTHER_ACCOUNT", "OTHER_CALL")
                ),
        )

        @JvmStatic
        fun showCaseNames(): List<String> = SHOW_CASES.keys.toList()

        @JvmStatic
        fun decisionCaseNames(): List<String> = DECISION_CASES.keys.toList()

        @JvmStatic
        fun ringCaseNames(): List<String> = RING_CASES.keys.toList()
    }
}
