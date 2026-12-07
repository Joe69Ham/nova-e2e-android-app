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
import com.wire.android.calling.telecom.NovaTelecom
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.GetNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import com.wire.kalium.logic.feature.call.usecase.ObserveActiveCallsUseCase
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class NovaForegroundRingingTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisionCases")
    fun `the decision opens the ringing screen only in the foreground for a new ringing attempt`(
        @Suppress("UNUSED_PARAMETER") name: String,
        input: NovaForegroundRingInput,
        expected: NovaForegroundRingDecision,
    ) {
        assertEquals(expected, novaForegroundRingDecision(input))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ringCases")
    fun `the screen opens only where the call notification would ring`(
        @Suppress("UNUSED_PARAMETER") name: String,
        notificationsEnabled: Boolean,
        importance: Int?,
        bypassesDnd: Boolean,
        filter: Int,
        callsFromAnyone: Boolean,
        expected: Boolean,
    ) {
        assertEquals(expected, novaWouldCallNotificationRing(notificationsEnabled, importance, bypassesDnd, filter, callsFromAnyone))
    }

    @Test
    fun `a ringing attempt in the foreground opens its ringing screen exactly once`() = runTest {
        val arrangement = Arrangement()
        val foregroundRinging = arrangement.arrange()

        assertTrue(foregroundRinging.maybeOpen(arrangement.request()))
        // The notification is posted again (update, or brought back after leaving the screen): no second open.
        assertFalse(foregroundRinging.maybeOpen(arrangement.request()))
        assertFalse(foregroundRinging.maybeOpen(arrangement.request(occurrence = 2L)))

        verify(exactly = 1) { arrangement.launcher.open(USER.toString(), CONVERSATION.toString()) }
    }

    @Test
    fun `a new attempt in the same conversation opens the ringing screen again`() = runTest {
        val arrangement = Arrangement()
        val foregroundRinging = arrangement.arrange()

        assertTrue(foregroundRinging.maybeOpen(arrangement.request()))
        arrangement.endInfo = endInfo(attemptId = "attempt-2")
        assertTrue(foregroundRinging.maybeOpen(arrangement.request()))

        verify(exactly = 2) { arrangement.launcher.open(USER.toString(), CONVERSATION.toString()) }
    }

    @Test
    fun `without a Kalium attempt id the ringing occurrence keeps it to one open`() = runTest {
        val arrangement = Arrangement()
        arrangement.endInfo = null
        val foregroundRinging = arrangement.arrange()

        assertTrue(foregroundRinging.maybeOpen(arrangement.request(occurrence = 5L)))
        assertFalse(foregroundRinging.maybeOpen(arrangement.request(occurrence = 5L)))
        assertTrue(foregroundRinging.maybeOpen(arrangement.request(occurrence = 6L)))
    }

    @Test
    fun `an attempt that is no longer incoming in Kalium never opens`() = runTest {
        listOf(CallStatus.ANSWERED, CallStatus.ESTABLISHED, CallStatus.REJECTED, CallStatus.MISSED, CallStatus.CLOSED).forEach { status ->
            val arrangement = Arrangement()
            arrangement.endInfo = endInfo(status = status)
            assertFalse(arrangement.arrange().maybeOpen(arrangement.request()), status.name)
            verify(exactly = 0) { arrangement.launcher.open(any(), any()) }
        }
    }

    @Test
    fun `a call that left the incoming list never opens`() = runTest {
        val arrangement = Arrangement()
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request(stillRinging = false)))
        verify(exactly = 0) { arrangement.launcher.open(any(), any()) }
    }

    @Test
    fun `an ongoing or outgoing call in another conversation keeps the old behaviour`() = runTest {
        listOf(CallStatus.STARTED, CallStatus.ANSWERED, CallStatus.ESTABLISHED).forEach { status ->
            val arrangement = Arrangement()
            arrangement.activeCalls = listOf(call(CONVERSATION), call(OTHER_CONVERSATION, status))
            assertFalse(arrangement.arrange().maybeOpen(arrangement.request()), status.name)
            verify(exactly = 0) { arrangement.launcher.open(any(), any()) }
        }
    }

    @Test
    fun `a joinable group call in another conversation does not block the ringing screen`() = runTest {
        val arrangement = Arrangement()
        arrangement.activeCalls = listOf(call(CONVERSATION), call(OTHER_CONVERSATION, CallStatus.STILL_ONGOING))
        assertTrue(arrangement.arrange().maybeOpen(arrangement.request()))
    }

    @Test
    fun `a system call keeps the old behaviour`() = runTest {
        val arrangement = Arrangement()
        every { arrangement.environment.isSystemInCall() } returns true
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
        verify(exactly = 0) { arrangement.launcher.open(any(), any()) }
    }

    @Test
    fun `a second call ringing while the first ringing screen is open does not replace it`() = runTest {
        val arrangement = Arrangement()
        val foregroundRinging = arrangement.arrange()
        val firstKey = NovaTelecom.key(USER.toString(), CONVERSATION.toString())
        val secondKey = NovaTelecom.key(USER.toString(), OTHER_CONVERSATION.toString())

        assertTrue(foregroundRinging.maybeOpen(arrangement.request(ringing = setOf(firstKey))))
        assertFalse(
            foregroundRinging.maybeOpen(
                arrangement.request(conversation = OTHER_CONVERSATION, ringing = setOf(firstKey, secondKey))
            )
        )
        // Once the first call stopped ringing, a later ringing call opens its own screen.
        assertTrue(
            foregroundRinging.maybeOpen(
                arrangement.request(conversation = OTHER_CONVERSATION, occurrence = 3L, ringing = setOf(secondKey))
            )
        )
        verify(exactly = 1) { arrangement.launcher.open(USER.toString(), OTHER_CONVERSATION.toString()) }
    }

    @Test
    fun `background, locked, silenced or another account keep the old behaviour`() = runTest {
        val cases: List<(Arrangement) -> NovaForegroundRingRequest> = listOf(
            { every { it.environment.isAppVisible() } returns false; it.request() },
            { every { it.environment.isDeviceLocked() } returns true; it.request() },
            { every { it.environment.wouldIncomingCallRing(any()) } returns false; it.request() },
            { it.request(currentSession = false) },
        )
        cases.forEach { case ->
            val arrangement = Arrangement()
            val request = case(arrangement)
            assertFalse(arrangement.arrange().maybeOpen(request))
            verify(exactly = 0) { arrangement.launcher.open(any(), any()) }
        }
    }

    @Test
    fun `a blocked attempt is not marked as opened`() = runTest {
        val arrangement = Arrangement()
        val foregroundRinging = arrangement.arrange()
        every { arrangement.environment.isDeviceLocked() } returns true
        assertFalse(foregroundRinging.maybeOpen(arrangement.request()))

        every { arrangement.environment.isDeviceLocked() } returns false
        assertTrue(foregroundRinging.maybeOpen(arrangement.request()))
    }

    @Test
    fun `a failing start of the ringing screen is reported as not opened`() = runTest {
        val arrangement = Arrangement()
        every { arrangement.launcher.open(any(), any()) } throws IllegalStateException("blocked")
        assertFalse(arrangement.arrange().maybeOpen(arrangement.request()))
    }

    private inner class Arrangement {
        val environment = mockk<NovaForegroundRingEnvironment>()
        val launcher = mockk<NovaIncomingScreenLauncher>(relaxed = true)
        val coreLogic = mockk<CoreLogic>()
        var endInfo: NovaCallEndInfo? = endInfo()
        var activeCalls: List<Call> = listOf(call(CONVERSATION))

        init {
            every { environment.isAppVisible() } returns true
            every { environment.isDeviceLocked() } returns false
            every { environment.isSystemInCall() } returns false
            every { environment.wouldIncomingCallRing(any()) } returns true
            every { coreLogic.getSessionScope(USER).calls.getNovaCallEndInfo } returns GetNovaCallEndInfoUseCase { conversationId, _ ->
                endInfo.takeIf { conversationId == CONVERSATION || conversationId == OTHER_CONVERSATION }
            }
            every { coreLogic.getSessionScope(USER).calls.observeActiveCalls } returns object : ObserveActiveCallsUseCase {
                override fun invoke(): Flow<List<Call>> = flowOf(activeCalls)
            }
        }

        fun request(
            conversation: ConversationId = CONVERSATION,
            occurrence: Long = 1L,
            currentSession: Boolean = true,
            stillRinging: Boolean = true,
            ringing: Set<String> = setOf(NovaTelecom.key(USER.toString(), conversation.toString())),
        ) = NovaForegroundRingRequest(
            userId = USER,
            conversationId = conversation,
            occurrence = occurrence,
            isCurrentSession = currentSession,
            channelId = "incoming",
            isStillRinging = { stillRinging },
            ringingCallKeys = { ringing },
        )

        fun arrange() = NovaForegroundRinging(
            context = mockk(relaxed = true),
            currentScreenManager = mockk(relaxed = true),
            coreLogic = coreLogic,
            environment = environment,
            launcher = launcher,
        )
    }

    companion object {
        private val USER = UserId("user", "domain")
        private val CONVERSATION = ConversationId("conversation", "domain")
        private val OTHER_CONVERSATION = ConversationId("other-conversation", "domain")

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
            isDeviceLocked = false,
            isStillRinging = true,
            attemptStatus = CallStatus.INCOMING,
            attemptAlreadyOpened = false,
            otherCallOngoing = false,
            wouldNotificationRing = true,
        )

        @JvmStatic
        fun decisionCases(): List<Arguments> = listOf(
            Arguments.of("foreground ringing call", OPEN_INPUT, NovaForegroundRingDecision.OPEN),
            Arguments.of("unknown attempt status", OPEN_INPUT.copy(attemptStatus = null), NovaForegroundRingDecision.OPEN),
            Arguments.of("other account", OPEN_INPUT.copy(isCurrentSession = false), NovaForegroundRingDecision.OTHER_ACCOUNT),
            Arguments.of("app in background", OPEN_INPUT.copy(isAppVisible = false), NovaForegroundRingDecision.NOT_VISIBLE),
            Arguments.of("device locked", OPEN_INPUT.copy(isDeviceLocked = true), NovaForegroundRingDecision.LOCKED),
            Arguments.of("left incoming list", OPEN_INPUT.copy(isStillRinging = false), NovaForegroundRingDecision.NOT_RINGING),
            Arguments.of("answered", OPEN_INPUT.copy(attemptStatus = CallStatus.ANSWERED), NovaForegroundRingDecision.NOT_RINGING),
            Arguments.of("declined", OPEN_INPUT.copy(attemptStatus = CallStatus.REJECTED), NovaForegroundRingDecision.NOT_RINGING),
            Arguments.of("missed", OPEN_INPUT.copy(attemptStatus = CallStatus.MISSED), NovaForegroundRingDecision.NOT_RINGING),
            Arguments.of("already opened", OPEN_INPUT.copy(attemptAlreadyOpened = true), NovaForegroundRingDecision.ALREADY_OPENED),
            Arguments.of("other call ongoing", OPEN_INPUT.copy(otherCallOngoing = true), NovaForegroundRingDecision.OTHER_CALL),
            Arguments.of("would not ring", OPEN_INPUT.copy(wouldNotificationRing = false), NovaForegroundRingDecision.SILENCED),
        )

        @JvmStatic
        fun ringCases(): List<Arguments> = listOf(
            Arguments.of(
                "no do not disturb", true, NotificationManager.IMPORTANCE_HIGH, false,
                NotificationManager.INTERRUPTION_FILTER_ALL, false, true
            ),
            Arguments.of(
                "filter unknown", true, NotificationManager.IMPORTANCE_HIGH, false,
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN, false, true
            ),
            Arguments.of(
                "notifications off", false, NotificationManager.IMPORTANCE_HIGH, false,
                NotificationManager.INTERRUPTION_FILTER_ALL, false, false
            ),
            Arguments.of(
                "channel missing", true, null, false,
                NotificationManager.INTERRUPTION_FILTER_ALL, false, false
            ),
            Arguments.of(
                "channel silent", true, NotificationManager.IMPORTANCE_LOW, false,
                NotificationManager.INTERRUPTION_FILTER_ALL, false, false
            ),
            Arguments.of(
                "channel default", true, NotificationManager.IMPORTANCE_DEFAULT, false,
                NotificationManager.INTERRUPTION_FILTER_ALL, false, true
            ),
            Arguments.of(
                "priority blocks", true, NotificationManager.IMPORTANCE_HIGH, false,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY, false, false
            ),
            Arguments.of(
                "priority bypass", true, NotificationManager.IMPORTANCE_HIGH, true,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY, false, true
            ),
            Arguments.of(
                "priority calls from anyone", true, NotificationManager.IMPORTANCE_HIGH, false,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY, true, true
            ),
            Arguments.of(
                "total silence", true, NotificationManager.IMPORTANCE_HIGH, true,
                NotificationManager.INTERRUPTION_FILTER_NONE, true, false
            ),
            Arguments.of(
                "alarms only", true, NotificationManager.IMPORTANCE_HIGH, true,
                NotificationManager.INTERRUPTION_FILTER_ALARMS, true, false
            ),
        )
    }
}
