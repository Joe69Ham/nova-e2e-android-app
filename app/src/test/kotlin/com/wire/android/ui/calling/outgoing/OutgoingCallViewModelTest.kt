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

package com.wire.android.ui.calling.outgoing

import com.wire.android.config.CoroutineTestExtension
import com.wire.android.media.CallRinger
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.IsLastCallClosedUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveOutgoingCallUseCase
import com.wire.kalium.logic.feature.call.usecase.StartCallUseCase
import io.mockk.MockKAnnotations
import com.wire.kalium.logic.data.call.CallType
import io.mockk.coEvery
import io.mockk.verify
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(CoroutineTestExtension::class)
class OutgoingCallViewModelTest {

    @Test
    fun `given an outgoing call, when the user ends call, then invoke endCall useCase and close the screen`() =
        runTest {
            // Given
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withEndingCall()
                .withStartCallSucceeding()
                .arrange()

            // When
            viewModel.hangUpCall()
            advanceUntilIdle()

            // Then
            with(arrangement) {
                coVerify(exactly = 1) { endCall(any()) }
                coVerify(exactly = 1) { callRinger.stop() }
            }
            assertTrue { viewModel.state.flowState is OutgoingCallState.FlowState.CallClosed }
        }

    @ParameterizedTest
    @MethodSource("callStartFailures")
    fun `given a start call error, when user tries to start a call, call ring tone is not called`(failure: StartCallUseCase.Result) =
        runTest {
            // Given
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallReturning(failure)
                .arrange()

            // When
            viewModel.initiateCall()

            // Then
            with(arrangement) {
                coVerify { startCall(any(), any()) }
                coVerify(exactly = 0) { callRinger.ring(any(), any(), any()) }
            }
        }

    @Test
    fun `given the video button was used, when starting the call, then a real video call is started`() =
        runTest {
            val (arrangement, viewModel) = Arrangement()
                .withStartWithVideo()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallReturning(StartCallUseCase.Result.StartFailure)
                .arrange()

            viewModel.initiateCall()

            coVerify { arrangement.startCall(any(), CallType.VIDEO) }
            coVerify(exactly = 0) { arrangement.startCall(any(), CallType.AUDIO) }
        }

    @Test
    fun `given the phone button was used, when starting the call, then an audio call is started`() =
        runTest {
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallReturning(StartCallUseCase.Result.StartFailure)
                .arrange()

            viewModel.initiateCall()

            coVerify { arrangement.startCall(any(), CallType.AUDIO) }
            coVerify(exactly = 0) { arrangement.startCall(any(), CallType.VIDEO) }
        }

    @Test
    fun `given this conversation is ringing for us, when the video button answers it, then no outgoing ring tone is played`() =
        runTest {
            val (arrangement, viewModel) = Arrangement()
                .withStartWithVideo()
                .withIncomingCallOnThisConversation()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallSucceeding()
                .arrange()

            viewModel.initiateCall()

            coVerify(atLeast = 1) { arrangement.startCall(any(), any()) }
            verify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
        }

    @Test
    fun `given no incoming call, when the call starts, then the outgoing ring tone is played`() =
        runTest {
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallSucceeding()
                .arrange()

            viewModel.initiateCall()

            verify(atLeast = 1) { arrangement.callRinger.ring(any(), any(), any()) }
        }

    @Test
    fun `given user already started a call, when user tries to start another call, then do not initiat a new one`() =
        runTest {

            // Given
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .arrange()

            // When
            viewModel.initiateCall()

            // Then
            with(arrangement) {
                coVerify(inverse = true) { startCall(any()) }
            }
        }

    private class Arrangement {

        @MockK
        private lateinit var establishedCalls: ObserveEstablishedCallsUseCase

        @MockK
        private lateinit var observeOutgoingCall: ObserveOutgoingCallUseCase

        @MockK
        private lateinit var isLastCallClosed: IsLastCallClosedUseCase

        @MockK
        lateinit var startCall: StartCallUseCase

        @MockK
        lateinit var callRinger: CallRinger

        @MockK
        lateinit var endCall: EndCallUseCase

        @MockK
        lateinit var incomingCalls: GetIncomingCallsUseCase

        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        var startWithVideo = false

        fun withStartWithVideo() = apply { startWithVideo = true }

        val outgoingCallViewModel by lazy {
            OutgoingCallViewModel(
                conversationId = dummyConversationId,
                startWithVideo = startWithVideo,
                observeEstablishedCalls = establishedCalls,
                observeOutgoingCall = observeOutgoingCall,
                startCall = startCall,
                endCall = endCall,
                isLastCallClosed = isLastCallClosed,
                callRinger = callRinger,
                incomingCalls = incomingCalls,
            )
        }

        init {
            MockKAnnotations.init(this)
            coEvery { isLastCallClosed.invoke(any(), any()) } returns flowOf(false)
            coEvery { establishedCalls() } returns flowOf(emptyList())
            every { callRinger.ring(any(), any(), any()) } returns Unit
            coEvery { incomingCalls() } returns flowOf(emptyList())
        }

        fun withIncomingCallOnThisConversation() = apply {
            coEvery { incomingCalls() } returns flowOf(listOf(call.copy(conversationId = dummyConversationId)))
        }

        fun withEndingCall(): Arrangement = apply {
            coEvery { endCall(any()) } returns Unit
            every { callRinger.stop() } returns Unit
        }

        fun withStartCallReturning(result: StartCallUseCase.Result): Arrangement = apply {
            coEvery { startCall(any(), any()) } returns result
        }

        fun withStartCallSucceeding() = apply {
            coEvery { startCall(any(), any()) } returns StartCallUseCase.Result.Success
        }

        fun withObserveOutgoingCallReturning(calls: List<Call>) = apply {
            coEvery { observeOutgoingCall() } returns flowOf(calls)
        }

        fun arrange() = this to outgoingCallViewModel
    }

    companion object {
        @JvmStatic
        fun callStartFailures(): List<StartCallUseCase.Result> = listOf(
            StartCallUseCase.Result.SyncFailure,
            StartCallUseCase.Result.StartFailure,
        )

        val call = Call(
            conversationId = ConversationId("caller", "domain"),
            status = CallStatus.STARTED,
            callerId = UserId("caller", "domain"),
            participants = listOf(),
            isMuted = true,
            isCameraOn = false,
            isCbrEnabled = false,
            maxParticipants = 0,
            conversationName = "ONE_ON_ONE Name",
            conversationType = Conversation.Type.OneOnOne,
            callerName = "otherUsername",
            callerTeamName = "team_1"
        )
    }
}
