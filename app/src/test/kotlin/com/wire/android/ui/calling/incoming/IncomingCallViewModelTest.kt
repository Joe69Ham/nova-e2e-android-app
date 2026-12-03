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
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.video.UpdateVideoStateUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.logic.feature.call.usecase.RejectCallUseCase
import com.wire.kalium.logic.feature.message.MessageOperationResult
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.impl.annotations.MockK
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
        lateinit var updateVideoState: UpdateVideoStateUseCase

        @MockK
        lateinit var observeEstablishedCalls: ObserveEstablishedCallsUseCase

        @MockK
        lateinit var endCall: EndCallUseCase

        @MockK
        lateinit var muteCall: MuteCallUseCase

        @MockK
        lateinit var sendTextMessage: com.wire.kalium.logic.feature.message.SendTextMessageUseCase

        @MockK
        lateinit var observeRecentlyEndedCallMetadata: com.wire.kalium.logic.feature.call.usecase.ObserveRecentlyEndedCallMetadataUseCase

        @MockK
        lateinit var callNotificationManager: CallNotificationManager

        @MockK
        lateinit var servicesManager: ServicesManager

        init {
            MockKAnnotations.init(this, relaxUnitFun = true)

            // Default empty values
            coEvery { rejectCall(any()) } returns Unit
            coEvery { acceptCall(any()) } returns Unit
            coEvery { incomingCalls.invoke() } returns flowOf(listOf(provideCall()))
            coEvery { observeEstablishedCalls.invoke() } returns flowOf(emptyList())
            coEvery { muteCall(any(), any()) } returns Unit
            coEvery { observeRecentlyEndedCallMetadata() } returns emptyFlow()
        }

        fun withRecentlyEnded(flow: Flow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>) = apply {
            coEvery { observeRecentlyEndedCallMetadata() } returns flow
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
            updateVideoState = updateVideoState,
            observeEstablishedCalls = observeEstablishedCalls,
            endCall = endCall,
            muteCall = muteCall,
            callNotificationManager = callNotificationManager,
            servicesManager = servicesManager,
            sendTextMessage = sendTextMessage,
            observeRecentlyEndedCallMetadata = observeRecentlyEndedCallMetadata,
        )
    }

    @Test
    fun `given the call was declined, when accept is tapped, then it is not answered`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()

        viewModel.declineCall()
        viewModel.acceptCall()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.rejectCall(conversationId = dummyConversationId) }
        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed)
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
    fun `given an incoming call, when the user declines with a message, then reject, send the text and open the chat`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .arrange()
        coEvery { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) } returns MessageOperationResult.Success

        viewModel.actions.test {
            viewModel.declineWithMessage("Rufe gleich zurück.")

            assertEquals(IncomingCallViewActions.RejectedWithMessage(dummyConversationId), awaitItem())
            coVerify { arrangement.rejectCall(conversationId = dummyConversationId) }
            coVerify { arrangement.sendTextMessage(dummyConversationId, "Rufe gleich zurück.", any(), any(), any(), any()) }
            assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed)
            assertTrue(viewModel.incomingCallState.closedByQuickReply)
            assertFalse(viewModel.incomingCallState.quickReplyFailed)
        }
    }

    @Test
    fun `given the message is not accepted, when declining with it, then the call is declined and the failure is visible`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        coEvery { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) } returns
            MessageOperationResult.Failure(CoreFailure.Unknown(null))

        viewModel.actions.test {
            viewModel.declineWithMessage("Kann gerade nicht.")

            assertEquals(IncomingCallViewActions.QuickReplyFailed(dummyConversationId), awaitItem())
            coVerify(exactly = 1) { arrangement.rejectCall(conversationId = dummyConversationId) }
            assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed)
            assertTrue(viewModel.incomingCallState.closedByQuickReply)
            assertTrue(viewModel.incomingCallState.quickReplyFailed)
        }
    }

    @Test
    fun `given the message does not return in time, when declining with it, then the failure is visible and the chat is not opened`() =
        runTest {
            val (arrangement, viewModel) = Arrangement().arrange()
            coEvery { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) } coAnswers {
                delay(60_000)
                MessageOperationResult.Success
            }

            viewModel.actions.test {
                viewModel.declineWithMessage("Schreib mir bitte.")

                assertEquals(IncomingCallViewActions.QuickReplyFailed(dummyConversationId), awaitItem())
            }
            assertTrue(viewModel.incomingCallState.closedByQuickReply)
            assertTrue(viewModel.incomingCallState.quickReplyFailed)
            assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed)
        }

    @Test
    fun `given decline itself fails, when a quick reply is confirmed, then nothing is sent and the buttons stay usable`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        coEvery { arrangement.rejectCall(any()) } throws IllegalStateException("reject failed")

        viewModel.actions.test {
            viewModel.declineWithMessage("Kann gerade nicht.")

            assertEquals(IncomingCallViewActions.QuickReplyFailed(dummyConversationId), awaitItem())
        }
        coVerify(exactly = 0) { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) }
        assertFalse(viewModel.incomingCallState.actionsLocked)
        assertFalse(viewModel.incomingCallState.closedByQuickReply)
        assertTrue(viewModel.incomingCallState.quickReplyFailed)
        assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default)
    }

    @Test
    fun `given the caller cancelled before the quick reply, when it is confirmed, then the call is not rejected and the buttons stay usable`() =
        runTest {
            val arrangement = Arrangement()
            var reads = 0
            coEvery { arrangement.incomingCalls() } answers {
                reads += 1
                if (reads == 1) flowOf(listOf(provideCall())) else flowOf(emptyList())
            }
            val viewModel = arrangement.arrange().second
            advanceUntilIdle()

            viewModel.declineWithMessage("Rufe gleich zurück.")
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.rejectCall(any()) }
            coVerify(exactly = 0) { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) }
            assertFalse(viewModel.incomingCallState.actionsLocked)
            assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default)
        }

    @Test
    fun `given a blank quick reply, when declining with it, then it is a plain decline`() = runTest {
        val (arrangement, viewModel) = Arrangement()
            .arrange()

        viewModel.actions.test {
            viewModel.declineWithMessage("   ")

            assertEquals(IncomingCallViewActions.RejectedCall(dummyConversationId), awaitItem())
            coVerify(inverse = true) { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) }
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
    fun `given an end event that looks missed, when the call disappears, then it is not labeled missed without a call id`() =
        runTest {
            val calls = MutableStateFlow(listOf(provideCall()))
            val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
            val arrangement = Arrangement().withRecentlyEnded(ended)
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()
            advanceUntilIdle()

            // Ein anderes Gespräch endet zuerst, danach dieses. Das Ereignis lässt sich nicht zuordnen.
            ended.emit(provideEndedMetadata(reason = 0))
            calls.value = emptyList()
            ended.emit(provideEndedMetadata(reason = 4))
            advanceUntilIdle()

            assertTrue { viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallClosed }
            assertTrue { viewModel.incomingCallState.missedCheckDone }
            assertTrue { !viewModel.incomingCallState.missedCall }
        }

    @Test
    fun `given the call was answered on another device, when it disappears, then it is not shown as missed`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall()))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()
        advanceUntilIdle()

        calls.value = emptyList()
        ended.emit(provideEndedMetadata(reason = 5, conversationId = dummyConversationId))
        advanceUntilIdle()

        assertTrue { viewModel.incomingCallState.missedCheckDone }
        assertTrue { !viewModel.incomingCallState.missedCall }
    }

    @Test
    fun `given this call was cancelled, when the end event arrives after the call is gone, then it is missed`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()

        calls.value = emptyList()
        assertFalse(viewModel.incomingCallState.missedCheckDone)

        ended.emit(
            provideEndedMetadata(reason = 4, conversationId = dummyConversationId, callId = "call-a")
        )

        assertTrue(viewModel.incomingCallState.missedCheckDone)
        assertTrue(viewModel.incomingCallState.missedCall)
    }

    @Test
    fun `given another conversation ended, when this call is cancelled, then only this end event is missed`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()
        val other = ConversationId("other", "domain")

        ended.emit(provideEndedMetadata(reason = 4, conversationId = other, callId = "other-call"))
        calls.value = emptyList()
        assertFalse(viewModel.incomingCallState.missedCheckDone)

        ended.emit(provideEndedMetadata(reason = 0, conversationId = dummyConversationId, callId = "call-a"))

        assertTrue(viewModel.incomingCallState.missedCall)
    }

    @Test
    fun `given a different call id ended, when this call is cancelled, then the other event is ignored`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()

        calls.value = emptyList()
        ended.emit(provideEndedMetadata(reason = 4, conversationId = dummyConversationId, callId = "call-b"))
        assertFalse(viewModel.incomingCallState.missedCheckDone)

        ended.emit(provideEndedMetadata(reason = 8, conversationId = dummyConversationId, callId = "call-a"))
        assertTrue(viewModel.incomingCallState.missedCall)
    }

    @Test
    fun `given a group call was cancelled, when it disappears, then it is missed and answered elsewhere is not`() =
        runTest {
            val calls = MutableStateFlow(listOf(provideCall(callId = "group-call")))
            val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
            val arrangement = Arrangement().withRecentlyEnded(ended)
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()

            calls.value = emptyList()
            ended.emit(
                provideEndedMetadata(
                    reason = 5,
                    conversationId = dummyConversationId,
                    callId = "group-call",
                    conversationType = Conversation.Type.Group.Regular,
                )
            )
            assertTrue(viewModel.incomingCallState.missedCheckDone)
            assertFalse(viewModel.incomingCallState.missedCall)

            // Eine neue Instanz: Grund 7 (läuft noch) ist ebenfalls kein verpasster Gruppenanruf.
            val stillCalls = MutableStateFlow(listOf(provideCall(callId = "group-call")))
            val stillEnded = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(
                extraBufferCapacity = 1
            )
            val stillArrangement = Arrangement().withRecentlyEnded(stillEnded)
            coEvery { stillArrangement.incomingCalls() } returns stillCalls
            val (_, stillViewModel) = stillArrangement.arrange()
            stillCalls.value = emptyList()
            stillEnded.emit(
                provideEndedMetadata(
                    reason = 7,
                    conversationId = dummyConversationId,
                    callId = "group-call",
                    conversationType = Conversation.Type.Group.Regular,
                )
            )
            assertFalse(stillViewModel.incomingCallState.missedCall)

            val missedCalls = MutableStateFlow(listOf(provideCall(callId = "group-call")))
            val missedEnded = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(
                extraBufferCapacity = 1
            )
            val missedArrangement = Arrangement().withRecentlyEnded(missedEnded)
            coEvery { missedArrangement.incomingCalls() } returns missedCalls
            val (_, missedViewModel) = missedArrangement.arrange()
            missedCalls.value = emptyList()
            missedEnded.emit(
                provideEndedMetadata(
                    reason = 4,
                    conversationId = dummyConversationId,
                    callId = "group-call",
                    conversationType = Conversation.Type.Group.Regular,
                )
            )
            assertTrue(missedViewModel.incomingCallState.missedCall)
        }

    @Test
    fun `given the call was declined here, when a missed end event arrives, then it stays not missed`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()

        viewModel.declineCall()
        calls.value = emptyList()
        ended.emit(provideEndedMetadata(reason = 4, conversationId = dummyConversationId, callId = "call-a"))
        advanceUntilIdle()

        assertTrue(viewModel.incomingCallState.missedCheckDone)
        assertFalse(viewModel.incomingCallState.missedCall)
    }

    @Test
    fun `given an outgoing or connected end, when the incoming call disappears, then it is not missed`() = runTest {
        val calls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val ended = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(extraBufferCapacity = 1)
        val arrangement = Arrangement().withRecentlyEnded(ended)
        coEvery { arrangement.incomingCalls() } returns calls
        val (_, viewModel) = arrangement.arrange()

        calls.value = emptyList()
        ended.emit(
            provideEndedMetadata(
                reason = 4,
                conversationId = dummyConversationId,
                callId = "call-a",
                outgoing = true,
            )
        )
        assertFalse(viewModel.incomingCallState.missedCall)

        val connectedCalls = MutableStateFlow(listOf(provideCall(callId = "call-a")))
        val connectedEnded = MutableSharedFlow<com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata>(
            extraBufferCapacity = 1
        )
        val connectedArrangement = Arrangement().withRecentlyEnded(connectedEnded)
        coEvery { connectedArrangement.incomingCalls() } returns connectedCalls
        val (_, connectedViewModel) = connectedArrangement.arrange()
        connectedCalls.value = emptyList()
        connectedEnded.emit(
            provideEndedMetadata(
                reason = 0,
                conversationId = dummyConversationId,
                callId = "call-a",
                durationSeconds = 12L,
            )
        )
        assertTrue(connectedViewModel.incomingCallState.missedCheckDone)
        assertFalse(connectedViewModel.incomingCallState.missedCall)
    }

    @Test
    fun `given answer is waiting on kalium, when decline is tapped, then the call is not rejected`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val (arrangement, viewModel) = Arrangement().arrange()
        coEvery { arrangement.acceptCall(any()) } coAnswers { gate.await() }

        viewModel.acceptCall()
        advanceUntilIdle()
        viewModel.declineCall()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
        coVerify(exactly = 0) { arrangement.rejectCall(any()) }
        assertTrue(viewModel.incomingCallState.actionsLocked)
        assertTrue(viewModel.incomingCallState.flowState !is IncomingCallState.FlowState.CallClosed)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted)
    }

    @Test
    fun `given the incoming call is already gone, when join anyway is confirmed, then the established call is kept`() =
        runTest {
            val calls = MutableStateFlow(listOf(provideCall()))
            val establishedId = ConversationId("value", "Domain")
            val arrangement = Arrangement()
                .withEstablishedCalls(flowOf(listOf(provideCall(establishedId, CallStatus.ESTABLISHED))))
            coEvery { arrangement.incomingCalls() } returns calls
            val (_, viewModel) = arrangement.arrange()

            viewModel.acceptCall()
            advanceUntilIdle()
            assertTrue(viewModel.incomingCallState.shouldShowJoinCallAnywayDialog)

            calls.value = emptyList()
            advanceUntilIdle()
            viewModel.acceptCallAnyway()
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.endCall(any()) }
            coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        }

    @Test
    fun `given audio replaced video, when the late video permission arrives, then the camera stays off and only audio answers`() =
        runTest {
            val (arrangement, viewModel) = Arrangement().arrange()

            val video = viewModel.reserveAccept(withVideo = true)
            val audio = viewModel.reserveAccept(withVideo = false)
            viewModel.onAcceptPermission(attemptId = video!!, microphoneGranted = true, cameraGranted = true)
            viewModel.onAcceptPermission(attemptId = audio!!, microphoneGranted = true, cameraGranted = false)
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState(dummyConversationId, VideoState.STOPPED) }
            coVerify(exactly = 1) { arrangement.acceptCall(dummyConversationId) }
            assertTrue(viewModel.incomingCallState.flowState is IncomingCallState.FlowState.CallAccepted)
        }

    @Test
    fun `given the accept attempt was declined, when its permission arrives later, then nothing is answered or written`() =
        runTest {
            val (arrangement, viewModel) = Arrangement().arrange()
            val video = viewModel.reserveAccept(withVideo = true)

            viewModel.declineCall()
            viewModel.onAcceptPermission(attemptId = video!!, microphoneGranted = true, cameraGranted = true)
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 0) { arrangement.acceptCall(any()) }
            coVerify(exactly = 1) { arrangement.rejectCall(dummyConversationId) }
        }

    @Test
    fun `given a quick reply is being sent, when accept is tapped, then the call is not answered`() = runTest {
        val (arrangement, viewModel) = Arrangement().arrange()
        coEvery { arrangement.sendTextMessage(any(), any(), any(), any(), any(), any()) } returns MessageOperationResult.Success

        viewModel.declineWithMessage("Kann gerade nicht.")
        viewModel.acceptCall()
        viewModel.bringBackNotificationIfNeeded()
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.acceptCall(any()) }
        verify(exactly = 0) { arrangement.callNotificationManager.bringBackIncomingCallNotification(any(), any()) }
    }

    companion object {
        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

        private fun provideCall(
            id: ConversationId = dummyConversationId,
            status: CallStatus = CallStatus.INCOMING,
            callId: String? = null,
        ) = Call(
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
            isCbrEnabled = false,
            callId = callId,
        )

        private fun provideEndedMetadata(
            reason: Int,
            conversationId: ConversationId? = null,
            callId: String? = null,
            outgoing: Boolean = false,
            durationSeconds: Long = 0L,
            conversationType: Conversation.Type = Conversation.Type.OneOnOne,
        ) = com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata(
            callEndReason = reason,
            callDetails = com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata.CallDetails(
                isCallScreenShare = false,
                screenShareDurationInSeconds = 0L,
                callScreenShareUniques = 0,
                isOutgoingCall = outgoing,
                callDurationInSeconds = durationSeconds,
                callParticipantsCount = 0,
                conversationServices = 0,
                callAVSwitchToggle = false,
                callVideoEnabled = false,
            ),
            conversationDetails = com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata.ConversationDetails(
                conversationType = conversationType,
                conversationSize = 2,
                conversationGuests = 0,
                conversationGuestsPro = 0,
            ),
            isTeamMember = false,
            conversationId = conversationId,
            callId = callId,
        )
    }
}
