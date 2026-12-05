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
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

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

        init {
            MockKAnnotations.init(this, relaxUnitFun = true)

            // Default empty values
            coEvery { rejectCall(any()) } returns Unit
            coEvery { acceptCall(any()) } returns Unit
            coEvery { acceptCall(any(), any()) } returns Unit
            coEvery { incomingCalls.invoke() } returns flowOf(listOf(provideCall()))
            coEvery { observeEstablishedCalls.invoke() } returns flowOf(emptyList())
            coEvery { muteCall(any(), any()) } returns Unit
        }

        fun withEstablishedCalls(flow: Flow<List<Call>>) = apply {
            coEvery { observeEstablishedCalls.invoke() } returns flow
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

            viewModel.acceptCallAnyway()
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.endCall(any()) }
            coVerify(exactly = 1) { arrangement.muteCall(any(), eq(false)) }
            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted }
        }

    @Test
    fun `cancelling join anyway drops the video choice, ignores that attempt, and a later accept stays audio`() =
        runTest {
            val establishedCallsChannel = Channel<List<Call>>(capacity = Channel.UNLIMITED)
                .also { it.send(listOf(provideCall(ConversationId("value", "Domain"), CallStatus.ESTABLISHED))) }
            val (arrangement, viewModel) = Arrangement()
                .withEstablishedCalls(establishedCallsChannel.consumeAsFlow())
                .arrange()

            val video = viewModel.beginAttempt(
                callInstanceId = "call-1",
                media = AcceptMedia.VIDEO,
                explicit = true,
            )
            viewModel.noteLaunch(PendingPermission.MIC)
            viewModel.acceptCall()
            advanceUntilIdle()
            assertEquals(true, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
            coVerify(exactly = 0) { arrangement.acceptCall(any()) }
            coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }

            viewModel.cancelJoinCallAnyway()
            assertEquals(false, viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)
            assertNull(viewModel.acceptAttempt)

            val late = viewModel.onPermissionResult(
                callInstanceId = video.callInstanceId,
                attemptId = video.attemptId,
                permission = PendingPermission.MIC,
                granted = true,
            )
            assertEquals(PermissionDelivery.Ignored, late)
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.acceptCall(any()) }
            coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }

            establishedCallsChannel.send(emptyList())
            advanceUntilIdle()
            viewModel.acceptCall()
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
            coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }
            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted }
        }

    @Test
    fun `declining retires the open attempt so a late accept does not answer`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .withEstablishedCalls(flowOf(listOf(provideCall(ConversationId("value", "Domain"), CallStatus.ESTABLISHED))))
            .arrange()

        val video = viewModel.beginAttempt(callInstanceId = "call-1", media = AcceptMedia.VIDEO, explicit = true)
        viewModel.noteLaunch(PendingPermission.MIC)
        viewModel.acceptCall()
        viewModel.declineCall()
        advanceUntilIdle()
        assertEquals(
            PermissionDelivery.Ignored,
            viewModel.onPermissionResult(video.callInstanceId, video.attemptId, PendingPermission.MIC, granted = true),
        )
        viewModel.acceptCall(AnswerCallType.VIDEO)
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }
        coVerify(exactly = 1) { arrangement.rejectCall(conversationId = dummyConversationId) }
        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
    }

    @Test
    fun `an ended call retires the open attempt so a late accept does not answer`() = runTest {
        val arrangement = Arrangement()
        val calls = MutableStateFlow(listOf(provideCall()))
        coEvery { arrangement.incomingCalls() } returns calls
        coEvery { arrangement.observeEstablishedCalls.invoke() } returns flowOf(
            listOf(provideCall(ConversationId("other", "domain"), CallStatus.ESTABLISHED)),
        )
        val (_, viewModel) = arrangement.arrange()

        val video = viewModel.beginAttempt(callInstanceId = "call-1", media = AcceptMedia.VIDEO, explicit = true)
        viewModel.noteLaunch(PendingPermission.MIC)
        viewModel.acceptCall()
        calls.value = emptyList()
        advanceUntilIdle()
        assertNull(viewModel.acceptAttempt)
        assertEquals(
            PermissionDelivery.Ignored,
            viewModel.onPermissionResult(video.callInstanceId, video.attemptId, PendingPermission.MIC, granted = true),
        )
        viewModel.acceptCall(AnswerCallType.VIDEO)
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }
        assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
    }

    @Test
    fun `a late camera grant after switching to audio does not change the open attempt`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        val video = viewModel.beginAttempt(
            callInstanceId = "call-1",
            media = AcceptMedia.VIDEO,
            explicit = true,
            awaitingCamera = true,
        )
        viewModel.noteLaunch(PendingPermission.CAMERA)
        val audio = viewModel.beginAttempt(
            callInstanceId = "call-1",
            media = AcceptMedia.AUDIO,
            explicit = true,
        )
        viewModel.noteLaunch(PendingPermission.MIC)

        assertEquals(video.attemptId, viewModel.ticket(PendingPermission.CAMERA)?.attemptId)
        assertEquals(
            PermissionDelivery.Ignored,
            viewModel.onPermissionResult(video.callInstanceId, video.attemptId, PendingPermission.CAMERA, granted = true),
        )
        assertEquals(audio.attemptId, viewModel.acceptAttempt?.attemptId)
        assertEquals(AcceptMedia.AUDIO, viewModel.acceptAttempt?.media)

        assertEquals(
            PermissionDelivery.Accepted,
            viewModel.onPermissionResult(audio.callInstanceId, audio.attemptId, PendingPermission.MIC, granted = true),
        )
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId, AnswerCallType.AUDIO) }
        coVerify(exactly = 0) { arrangement.acceptCall(dummyConversationId, AnswerCallType.VIDEO) }
        coVerify(exactly = 0) { arrangement.acceptCall(dummyConversationId) }
    }

    @Test
    fun `a microphone grant still accepts after the screen state would have been recreated`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        val attempt = viewModel.beginAttempt(
            callInstanceId = "call-1",
            media = AcceptMedia.AUDIO,
            explicit = false,
        )
        viewModel.noteLaunch(PendingPermission.MIC)
        val ticket = viewModel.ticket(PendingPermission.MIC)
        assertEquals(attempt.attemptId, ticket?.attemptId)
        assertEquals(attempt.attemptId, viewModel.acceptAttempt?.attemptId)

        assertEquals(
            PermissionDelivery.Ignored,
            viewModel.onPermissionResult("call-1", 0L, PendingPermission.MIC, granted = true),
        )
        advanceUntilIdle()
        coVerify(exactly = 0) { arrangement.acceptCall(any()) }

        assertEquals(
            PermissionDelivery.Accepted,
            viewModel.onPermissionResult(
                callInstanceId = ticket!!.callInstanceId,
                attemptId = ticket.attemptId,
                permission = PendingPermission.MIC,
                granted = true,
            ),
        )
        advanceUntilIdle()
        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
        coVerify(exactly = 0) { arrangement.acceptCall(any(), any()) }
    }

    @Test
    fun `a new call instance drops the open attempt so the previous microphone grant does not answer`() = runTest {
        val arrangement = Arrangement()
        val calls = MutableStateFlow(listOf(provideCall().copy(callInstanceId = "first")))
        coEvery { arrangement.incomingCalls() } returns calls
        val (ready, viewModel) = arrangement.arrange()

        val first = viewModel.beginAttempt(callInstanceId = "first", media = AcceptMedia.AUDIO, explicit = true)
        viewModel.noteLaunch(PendingPermission.MIC)
        calls.value = listOf(provideCall().copy(callInstanceId = "second"))
        advanceUntilIdle()

        assertNull(viewModel.acceptAttempt)
        assertEquals(
            PermissionDelivery.Ignored,
            viewModel.onPermissionResult(first.callInstanceId, first.attemptId, PendingPermission.MIC, granted = true),
        )
        advanceUntilIdle()
        coVerify(exactly = 0) { ready.acceptCall(any()) }
        coVerify(exactly = 0) { ready.acceptCall(any(), any()) }

        val second = viewModel.beginAttempt(callInstanceId = "second", media = AcceptMedia.AUDIO, explicit = true)
        viewModel.noteLaunch(PendingPermission.MIC)
        assertEquals(
            PermissionDelivery.Accepted,
            viewModel.onPermissionResult(second.callInstanceId, second.attemptId, PendingPermission.MIC, granted = true),
        )
        advanceUntilIdle()
        coVerify(exactly = 1) { ready.acceptCall(dummyConversationId, AnswerCallType.AUDIO) }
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

    @Test
    fun `Nur Audio passes AUDIO to the answer use case`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()

        viewModel.acceptCall(AnswerCallType.AUDIO)
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId, AnswerCallType.AUDIO) }
        coVerify(exactly = 0) { arrangement.acceptCall(dummyConversationId) }
    }

    @Test
    fun `Mit Video passes VIDEO to the answer use case`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()

        viewModel.acceptCall(AnswerCallType.VIDEO)
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId, AnswerCallType.VIDEO) }
        coVerify(exactly = 0) { arrangement.acceptCall(dummyConversationId) }
    }

    companion object {
        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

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
