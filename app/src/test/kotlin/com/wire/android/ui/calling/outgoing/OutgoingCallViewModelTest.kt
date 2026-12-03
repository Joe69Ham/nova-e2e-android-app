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
import com.wire.kalium.logic.feature.call.usecase.IsLastCallClosedUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveOutgoingCallUseCase
import com.wire.kalium.logic.feature.call.usecase.StartCallUseCase
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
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

    @Test
    fun `given the camera was turned on while ringing, when the screen is created again, then the choice stays until the write succeeds`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallSucceeding()
                .arrange()

            viewModel.onCameraRequested(true)
            assertEquals(true, viewModel.pendingCameraChoice())

            // Der erste Bildschirm ist weg, bevor das Schreiben fertig war. Die Wahl bleibt.
            viewModel.onCameraRequested(false)
            assertEquals(false, viewModel.pendingCameraChoice())
            assertEquals(true, viewModel.completeCameraHandoff())
            viewModel.onCameraRequested(true)
            assertEquals(false, viewModel.state.cameraRequested)
            assertEquals(null, viewModel.pendingCameraChoice())
            assertEquals(false, viewModel.completeCameraHandoff())
        }

    @Test
    fun `given the view model was recreated, when the original start is restored, then the established call is kept`() =
        runTest {
            val established = MutableSharedFlow<List<Call>>(extraBufferCapacity = 1)
            val (arrangement, viewModel) = Arrangement()
                .withEstablishedCalls(established)
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .arrange()
            val connectedAt = 6_000L

            established.emit(
                listOf(
                    call.copy(
                        conversationId = arrangement.dummyConversationId,
                        status = CallStatus.ESTABLISHED,
                        establishedTime = kotlin.time.Instant.fromEpochMilliseconds(connectedAt),
                    )
                )
            )
            advanceUntilIdle()
            assertEquals(OutgoingCallState.FlowState.Default, viewModel.state.flowState)

            viewModel.bindAttempt(5_000L)
            advanceUntilIdle()

            assertEquals(OutgoingCallState.FlowState.CallEstablished, viewModel.state.flowState)
        }

    @Test
    fun `given end call has not returned, when the user hangs up, then the outgoing screen stays until the call is over`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val (arrangement, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withEndingCall()
                .withStartCallSucceeding()
                .arrange()
            coEvery { arrangement.endCall(any()) } coAnswers { gate.await() }

            viewModel.hangUpCall()
            advanceUntilIdle()

            assertEquals(OutgoingCallState.FlowState.Default, viewModel.state.flowState)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(OutgoingCallState.FlowState.CallClosed, viewModel.state.flowState)
        }

    @Test
    fun `given a previous call is still established, when this call starts, then it is not treated as connected`() =
        runTest {
            val established = MutableSharedFlow<List<Call>>(extraBufferCapacity = 1)
            val (arrangement, viewModel) = Arrangement()
                .withEstablishedCalls(established)
                .withObserveOutgoingCallReturning(emptyList())
                .withStartCallSucceeding()
                .arrange()
            val previous = call.copy(
                conversationId = arrangement.dummyConversationId,
                status = CallStatus.ESTABLISHED,
                establishedTime = Instant.fromEpochMilliseconds(1_000L),
            )

            established.emit(listOf(previous))
            advanceUntilIdle()

            assertEquals(OutgoingCallState.FlowState.Default, viewModel.state.flowState)

            established.emit(
                listOf(
                    previous.copy(
                        establishedTime = Instant.fromEpochMilliseconds(System.currentTimeMillis() + 60_000L),
                    )
                )
            )
            advanceUntilIdle()

            assertEquals(OutgoingCallState.FlowState.CallEstablished, viewModel.state.flowState)
        }

    @Test
    fun `given the outgoing call has not started, when the user hangs up, then it never starts or rings`() = runTest {
        val outgoing = MutableSharedFlow<List<Call>>()
        val (arrangement, viewModel) = Arrangement()
            .withOutgoingCallFlow(outgoing)
            .withEndingCall()
            .withStartCallSucceeding()
            .arrange()

        viewModel.hangUpCall()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.endCall(any()) }
        coVerify(exactly = 0) { arrangement.startCall(any(), any()) }
        coVerify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
        assertEquals(OutgoingCallState.FlowState.CallClosed, viewModel.state.flowState)

        outgoing.emit(emptyList())
        advanceUntilIdle()

        coVerify(exactly = 0) { arrangement.startCall(any(), any()) }
        coVerify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
        assertEquals(OutgoingCallState.FlowState.CallClosed, viewModel.state.flowState)
    }

    @Test
    fun `given start is still running, when the user hangs up, then the call ends without ringing or navigating`() =
        runTest {
            val startGate = CompletableDeferred<StartCallUseCase.Result>()
            val established = MutableSharedFlow<List<Call>>(extraBufferCapacity = 1)
            val arrangement = Arrangement()
                .withObserveOutgoingCallReturning(emptyList())
                .withEstablishedCalls(established)
                .withEndingCall()
            coEvery { arrangement.startCall(any(), any()) } coAnswers { startGate.await() }
            val viewModel = arrangement.outgoingCallViewModel

            viewModel.hangUpCall()
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
            assertEquals(OutgoingCallState.FlowState.Default, viewModel.state.flowState)

            startGate.complete(StartCallUseCase.Result.Success)
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.endCall(any()) }
            coVerify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
            assertEquals(OutgoingCallState.FlowState.CallClosed, viewModel.state.flowState)

            established.emit(
                listOf(
                    call.copy(
                        conversationId = arrangement.dummyConversationId,
                        status = CallStatus.ESTABLISHED,
                        establishedTime = kotlin.time.Instant.fromEpochMilliseconds(System.currentTimeMillis() + 60_000L),
                    )
                )
            )
            advanceUntilIdle()

            assertEquals(OutgoingCallState.FlowState.CallClosed, viewModel.state.flowState)
            coVerify(exactly = 0) { arrangement.callRinger.ring(any(), any(), any()) }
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

        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

        val outgoingCallViewModel by lazy {
            OutgoingCallViewModel(
                conversationId = dummyConversationId,
                observeEstablishedCalls = establishedCalls,
                observeOutgoingCall = observeOutgoingCall,
                startCall = startCall,
                endCall = endCall,
                isLastCallClosed = isLastCallClosed,
                callRinger = callRinger
            )
        }

        init {
            MockKAnnotations.init(this)
            coEvery { isLastCallClosed.invoke(any(), any()) } returns flowOf(false)
            coEvery { establishedCalls() } returns flowOf(emptyList())
            every { callRinger.ring(any(), any(), any()) } returns Unit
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

        fun withOutgoingCallFlow(flow: Flow<List<Call>>) = apply {
            coEvery { observeOutgoingCall() } returns flow
        }

        fun withEstablishedCalls(flow: kotlinx.coroutines.flow.Flow<List<Call>>) = apply {
            coEvery { establishedCalls() } returns flow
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
