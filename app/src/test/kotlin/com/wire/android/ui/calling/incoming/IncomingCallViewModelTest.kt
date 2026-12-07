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

package com.wire.android.ui.calling.incoming

import app.cash.turbine.test
import com.wire.android.config.CoroutineTestExtension
import com.wire.android.framework.TestUser
import com.wire.android.notification.CallNotificationManager
import com.wire.android.services.ServicesManager
import com.wire.android.ui.calling.common.NovaCallEndKind
import com.wire.android.util.CurrentTimeProvider
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.GetNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import com.wire.kalium.logic.feature.call.usecase.ObserveNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.RejectCallUseCase
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.impl.annotations.MockK
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(CoroutineTestExtension::class)
class IncomingCallViewModelTest {

    class Arrangement {

        @MockK
        lateinit var rejectCall: RejectCallUseCase

        @MockK
        lateinit var incomingCalls: GetIncomingCallsUseCase

        @MockK
        lateinit var acceptCall: AnswerCallUseCase

        @MockK
        lateinit var observeEstablishedCalls: ObserveEstablishedCallsUseCase

        @MockK
        lateinit var endCall: EndCallUseCase

        @MockK
        lateinit var muteCall: MuteCallUseCase

        @MockK
        lateinit var callNotificationManager: CallNotificationManager

        @MockK
        lateinit var servicesManager: ServicesManager

        var novaCallEndInfo: NovaCallEndInfo? = null
        /** End info of attempts read by id (what the repository keeps after a newer attempt replaced them). */
        val attemptInfos = mutableMapOf<String, NovaCallEndInfo>()
        val observedEndInfo = MutableStateFlow<NovaCallEndInfo?>(null)

        init {
            MockKAnnotations.init(this, relaxUnitFun = true)

            // Default empty values
            coEvery { rejectCall(any()) } returns Unit
            coEvery { acceptCall(any()) } returns Unit
            coEvery { incomingCalls.invoke() } returns flowOf(listOf(provideCall()))
            coEvery { observeEstablishedCalls.invoke() } returns flowOf(emptyList())
            coEvery { muteCall(any(), any()) } returns Unit
        }

        fun withEstablishedCalls(flow: Flow<List<Call>>) = apply {
            coEvery { observeEstablishedCalls.invoke() } returns flow
        }

        fun withEndInfo(info: NovaCallEndInfo?) = apply {
            novaCallEndInfo = info
        }

        fun withEndCall(action: suspend () -> Unit) = apply {
            coEvery { endCall(any()) } coAnswers { action() }
        }

        fun arrange() = this to IncomingCallViewModel(
            conversationId = dummyConversationId,
            currentAccount = TestUser.SELF_USER_ID,
            incomingCalls = incomingCalls,
            rejectCall = rejectCall,
            acceptCall = acceptCall,
            observeEstablishedCalls = observeEstablishedCalls,
            endCall = endCall,
            muteCall = muteCall,
            callNotificationManager = callNotificationManager,
            servicesManager = servicesManager,
            getNovaCallEndInfo = GetNovaCallEndInfoUseCase { _, attemptId ->
                if (attemptId == null) novaCallEndInfo else attemptInfos[attemptId] ?: novaCallEndInfo?.takeIf { it.attemptId == attemptId }
            },
            observeNovaCallEndInfo = ObserveNovaCallEndInfoUseCase { observedEndInfo },
            currentTimeProvider = CurrentTimeProvider { Instant.fromEpochMilliseconds(NOW_MS) },
        )
    }

    @Test
    fun `given an incoming call, when the user decline the call, then the reject call use case is called`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .arrange()

        viewModel.actions.test {
            viewModel.declineCall()

            coVerifyOrder {
                arrangement.callNotificationManager.hideIncomingCallNotification(
                    TestUser.SELF_USER_ID.toString(), dummyConversationId.toString()
                )
                arrangement.rejectCall(conversationId = dummyConversationId)
            }
            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
            assertEquals(IncomingCallViewActions.RejectedCall(dummyConversationId), awaitItem())
        }
    }

    @Test
    fun `given no ongoing call, when user tries to accept an incoming call, then invoke answerCall call use case`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .arrange()

        viewModel.acceptCall()
        advanceUntilIdle()

        coVerifyOrder {
            arrangement.servicesManager.startCallServiceForAnswering(TestUser.SELF_USER_ID, dummyConversationId)
            arrangement.callNotificationManager.markIncomingCallAnswered(TestUser.SELF_USER_ID, dummyConversationId)
            arrangement.acceptCall(conversationId = dummyConversationId)
        }
        coVerify(inverse = true) { arrangement.endCall(any()) }
        assertEquals(false, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted }
    }

    @Test
    fun `given an ongoing call, when user tries to accept an incoming call, then show JoinCallAnywayDialog`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .withEstablishedCalls(flowOf(listOf(provideCall(ConversationId("value", "Domain"), CallStatus.ESTABLISHED))))
            .arrange()

        viewModel.acceptCall()

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default }
        assertEquals(true, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
        coVerify(inverse = true) { arrangement.acceptCall(conversationId = any()) }
    }

    @Test
    fun `given an ongoing call, when user confirms dialog to accept an incoming call, then end current call and accept the newer one`() =
        runTest {
            val establishedCallsChannel = Channel<List<Call>>(capacity = Channel.UNLIMITED)
                .also { it.send(listOf(provideCall(ConversationId("value", "Domain"), CallStatus.ESTABLISHED))) }
            val (arrangement, viewModel) = Arrangement()
                .withEstablishedCalls(establishedCallsChannel.consumeAsFlow())
                .withEndCall { establishedCallsChannel.send(listOf()) }
                .arrange()

            // The dialog is shown for the ringing call first; confirming it accepts exactly that call.
            viewModel.acceptCall()
            advanceUntilIdle()
            assertEquals(true, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
            viewModel.acceptCallAnyway()
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.endCall(any()) }
            coVerify(exactly = 1) { arrangement.muteCall(any(), eq(false)) }
            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted }
        }

    @Test
    fun `given join dialog displayed, when user dismisses it, then hide it`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .withEstablishedCalls(flowOf(listOf(provideCall(status = CallStatus.ESTABLISHED))))
            .arrange()

        viewModel.acceptCall()

        viewModel.dismissJoinCallAnywayDialog()

        assertEquals(false, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
    }

    @Test
    fun `given call not accepted, when bringing back notification, then bring back notification`() = runTest {
        // given
        val (arrangement, viewModel) = Arrangement()
            .arrange()
        // when
        viewModel.bringBackNotificationIfNeeded()
        // then
        coVerify(exactly = 1) {
            arrangement.callNotificationManager.bringBackIncomingCallNotification(
                TestUser.SELF_USER_ID.toString(),
                dummyConversationId.toString(),
            )
        }
    }

    @Test
    fun `given call being accepted but unlock required, when bringing back notification, then do not bring back notification`() = runTest {
        // given
        val (arrangement, viewModel) = Arrangement()
            .arrange()
        // when
        viewModel.bringBackNotificationIfNeeded()
        // then
        coVerify(exactly = 1) {
            arrangement.callNotificationManager.bringBackIncomingCallNotification(
                TestUser.SELF_USER_ID.toString(),
                dummyConversationId.toString(),
            )
        }
    }

    @Test
    fun `given call accepted, when bringing back notification, then bring back notification`() = runTest {
        // given
        val (arrangement, viewModel) = Arrangement()
            .arrange()
        viewModel.acceptCall()
        advanceUntilIdle()
        // when
        viewModel.bringBackNotificationIfNeeded()
        // then
        coVerify(exactly = 0) {
            arrangement.callNotificationManager.bringBackIncomingCallNotification(
                dummyConversationId.toString(),
                TestUser.SELF_USER_ID.toString()
            )
        }
    }

    @Test
    fun `a stale ANSWERED call does not block accept`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .withEstablishedCalls(flowOf(listOf(provideCall(status = CallStatus.ANSWERED))))
            .arrange()

        viewModel.acceptCall()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
        assertEquals(false, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
    }

    @Test
    fun `a repeated tap answers only once`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        viewModel.acceptCall()
        viewModel.acceptCall()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
        verify(exactly = 1) {
            arrangement.callNotificationManager.markIncomingCallAnswered(TestUser.SELF_USER_ID, dummyConversationId)
        }
        verify(exactly = 1) { arrangement.servicesManager.startCallServiceForAnswering(TestUser.SELF_USER_ID, dummyConversationId) }
    }

    @Test
    fun `a closed call is not blocked waiting for established calls`() = runTest {
        val arrangement = Arrangement()
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        coEvery { arrangement.observeEstablishedCalls.invoke() } returns emptyFlow()
        val (_, viewModel) = arrangement.arrange()

        calls.value = emptyList()
        advanceUntilIdle()
        viewModel.acceptCall()
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
    }

    @Test
    fun `a closed call cannot be answered or shown again`() = runTest {
        val arrangement = Arrangement()
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()

        calls.value = emptyList()
        advanceUntilIdle()
        viewModel.acceptCall()
        viewModel.bringBackNotificationIfNeeded()
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        verify(exactly = 0) { arrangement.callNotificationManager.bringBackIncomingCallNotification(any(), any()) }
        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
    }

    private fun TestScope.closeRingingCall(info: NovaCallEndInfo?): IncomingCallViewModel {
        val arrangement = Arrangement().withEndInfo(info)
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()
        advanceUntilIdle()
        calls.value = emptyList()
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `given a 1to1 call rang and the caller cancelled, when it leaves the list, then the missed end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.MISSED))

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
        assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)
        assertEquals(Instant.fromEpochMilliseconds(NOW_MS), viewModel.incomingCallState.endScreen?.endedAt)
        assertEquals(TestUser.SELF_USER_ID, viewModel.incomingCallState.endScreen?.selfUserId)
    }

    @Test
    fun `given a call answered on another own device, when it leaves the list, then no end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.CLOSED, answeredElsewhere = true))

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given a call declined from the notification, when it leaves the list, then no end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.REJECTED, cause = NovaCallEndCause.REJECTED, localEnd = true))

        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given a call answered from the notification, when it leaves the list, then no end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.ANSWERED))

        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given a group call rang and was cancelled, when it leaves the list, then no end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.MISSED, type = Conversation.Type.Group.Regular))

        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given the screen never saw the call ring, when the list has no call, then no end screen shows`() = runTest {
        val (_, viewModel) = Arrangement()
            .withEndInfo(endInfo(status = CallStatus.MISSED))
            .also { coEvery { it.incomingCalls() } returns flowOf(emptyList()) }
            .arrange()
        advanceUntilIdle()

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given a local end while ringing, like accepting another call, when it leaves the list, then no end screen shows`() =
        runTest {
            val viewModel = closeRingingCall(endInfo(status = CallStatus.CLOSED, cause = NovaCallEndCause.LOCAL, localEnd = true))

            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
            assertNull(viewModel.incomingCallState.endScreen)
        }

    @Test
    fun `given a technical error while ringing, when it leaves the list, then no end screen shows`() = runTest {
        val viewModel = closeRingingCall(endInfo(status = CallStatus.CLOSED, cause = NovaCallEndCause.ERROR, storedAsMissed = false))

        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `given a missed end screen, when a new call rings in the same conversation, then it replaces the end screen`() = runTest {
        val arrangement = Arrangement().withEndInfo(endInfo(status = CallStatus.MISSED))
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()
        calls.value = emptyList()
        advanceUntilIdle()
        assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)

        calls.value = listOf(provideCall())
        advanceUntilIdle()

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default }
        assertNull(viewModel.incomingCallState.endScreen)

        // and the new call can be missed again
        calls.value = emptyList()
        advanceUntilIdle()
        assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)
    }

    @Test
    fun `given another own client declined before the close, when the call leaves the list, then no missed screen shows`() =
        runTest {
            val viewModel = closeRingingCall(endInfo(status = CallStatus.MISSED).copy(answeredElsewhere = true))

            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
            assertNull(viewModel.incomingCallState.endScreen)
        }

    @Test
    fun `given a shown missed screen, when another own client's decline arrives after the close, then the screen is withdrawn`() =
        runTest {
            val missed = endInfo(status = CallStatus.MISSED)
            val arrangement = Arrangement().withEndInfo(missed)
            arrangement.observedEndInfo.value = missed
            val calls = MutableStateFlow(listOf(provideCall()))
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()
            calls.value = emptyList()
            advanceUntilIdle()
            assertEquals(false, viewModel.incomingCallState.endScreen?.withdrawn)

            arrangement.observedEndInfo.value = missed.copy(answeredElsewhere = true)
            advanceUntilIdle()

            assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)
            assertEquals(true, viewModel.incomingCallState.endScreen?.withdrawn)
        }

    @Test
    fun `given a shown missed screen, when an older attempt is reported handled elsewhere, then the screen stays`() =
        runTest {
            val missed = endInfo(status = CallStatus.MISSED)
            val arrangement = Arrangement().withEndInfo(missed)
            val calls = MutableStateFlow(listOf(provideCall()))
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()
            calls.value = emptyList()
            advanceUntilIdle()

            arrangement.observedEndInfo.value = missed.copy(attemptId = "another-attempt", answeredElsewhere = true)
            advanceUntilIdle()

            assertEquals(false, viewModel.incomingCallState.endScreen?.withdrawn)
        }

    @Test
    fun `given call A ended during the permission prompt and call B rings, when the permission is granted, then B is not accepted`() =
        runTest {
            // A will be missed, so its end screen keeps the activity open (the case Wire never had).
            val arrangement = Arrangement().withEndInfo(endInfo(status = CallStatus.MISSED))
            val calls = MutableStateFlow(listOf(provideCall()))
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()
            advanceUntilIdle()

            // Tap on Accept for A; the microphone prompt opens.
            assertTrue(viewModel.beginAccept())
            // A ends while the prompt is open (missed), then B rings in the same conversation.
            calls.value = emptyList()
            advanceUntilIdle()
            assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)
            calls.value = listOf(provideCall())
            advanceUntilIdle()

            // The prompt returns "granted" for the tap on A.
            viewModel.confirmAccept()
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.acceptCall(any()) }
            verify(exactly = 0) { arrangement.servicesManager.startCallServiceForAnswering(any(), any()) }
            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default }
        }

    @Test
    fun `given a tap on Accept, when the permission is granted for the same ringing call, then it is accepted`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        advanceUntilIdle()

        assertTrue(viewModel.beginAccept())
        viewModel.confirmAccept()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
    }

    @Test
    fun `given the ringing attempt was replaced before the close, when it leaves the list, then its own end info is evaluated`() =
        runTest {
            val arrangement = Arrangement()
            val ringingA = endInfo(status = CallStatus.INCOMING, cause = null, storedAsMissed = false).copy(attemptId = "attempt-a")
            arrangement.novaCallEndInfo = ringingA
            val calls = MutableStateFlow(listOf(provideCall()))
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()
            advanceUntilIdle()

            // A was missed, and the newest snapshot is already a newer attempt B that is not missed.
            arrangement.attemptInfos["attempt-a"] = endInfo(status = CallStatus.MISSED).copy(attemptId = "attempt-a")
            arrangement.novaCallEndInfo = endInfo(status = CallStatus.STARTED, cause = null, storedAsMissed = false)
                .copy(attemptId = "attempt-b")
            calls.value = emptyList()
            advanceUntilIdle()

            assertEquals(NovaCallEndKind.Missed, viewModel.incomingCallState.endScreen?.kind)
            assertEquals("attempt-a", viewModel.incomingCallState.endScreen?.attemptId)
        }

    @Test
    fun `given the user declined on this screen, then no end screen shows`() = runTest {
        val (_, viewModel) = Arrangement()
            .withEndInfo(endInfo(status = CallStatus.REJECTED))
            .arrange()

        viewModel.declineCall()
        advanceUntilIdle()

        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
        assertNull(viewModel.incomingCallState.endScreen)
    }

    @Test
    fun `the ringing attempt id follows exactly the attempt ringing on this screen`() = runTest {
        val arrangement = Arrangement().withEndInfo(endInfo(CallStatus.INCOMING))
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()
        advanceUntilIdle()
        assertEquals("attempt-1", viewModel.ringingAttemptId)

        arrangement.withEndInfo(endInfo(CallStatus.MISSED))
        calls.value = emptyList()
        advanceUntilIdle()
        assertNull(viewModel.ringingAttemptId)

        // The same conversation rings again (behind the end screen): the new attempt, never the old one.
        arrangement.withEndInfo(endInfo(CallStatus.INCOMING).copy(attemptId = "attempt-2"))
        calls.value = listOf(provideCall())
        advanceUntilIdle()
        assertEquals("attempt-2", viewModel.ringingAttemptId)
    }

    companion object {
        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

        private const val NOW_MS = 1_000_000L

        private fun endInfo(
            status: CallStatus,
            type: Conversation.Type = Conversation.Type.OneOnOne,
            answeredElsewhere: Boolean = false,
            cause: NovaCallEndCause? = NovaCallEndCause.CANCELLED,
            localEnd: Boolean = false,
            // What OnCloseCall decided for a caller's cancel of a call that rang here unanswered.
            storedAsMissed: Boolean = true,
        ) = NovaCallEndInfo(
            attemptId = "attempt-1",
            conversationType = type,
            callStatus = status,
            callerId = UserId("caller", "domain"),
            establishedTime = null,
            endCause = if (answeredElsewhere) NovaCallEndCause.ANSWERED_ELSEWHERE else cause,
            localEnd = localEnd,
            endedTime = null,
            answeredElsewhere = answeredElsewhere,
            storedAsMissed = storedAsMissed,
        )

        private fun provideCall(id: ConversationId = dummyConversationId, status: CallStatus = CallStatus.INCOMING) = Call(
            conversationId = id,
            status = status,
            callerId = UserId("caller", "domain"),
            participants = listOf(),
            isMuted = false,
            isCameraOn = false,
            maxParticipants = 0,
            conversationName = "ONE_ON_ONE Name",
            conversationType = Conversation.Type.OneOnOne,
            callerName = "otherUsername",
            callerTeamName = "team_1",
            isCbrEnabled = false
        )
    }
}
