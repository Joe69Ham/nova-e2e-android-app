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
import com.wire.android.ui.calling.common.NovaCallEndKind
import com.wire.android.util.CurrentTimeProvider
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.IsLastCallClosedUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveOutgoingCallUseCase
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import com.wire.kalium.logic.feature.call.usecase.StartCallUseCase
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.time.Instant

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
            assertNull(viewModel.state.endScreen)
        }

    @Test
    fun `given the callee declined with the Nova signal, when the call closes, then the declined end screen shows`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.DECLINED_BY_CALLEE))
                .withLastCallClosed()
                .arrange()
            advanceUntilIdle()

            assertTrue { viewModel.state.flowState is OutgoingCallState.FlowState.CallClosed }
            assertEquals(NovaCallEndKind.Declined, viewModel.state.endScreen?.kind)
        }

    @Test
    fun `given an AVS timeout without a local end, when the call closes, then the no answer end screen shows`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.TIMEOUT))
                .withLastCallClosed()
                .arrange()
            advanceUntilIdle()

            assertEquals(NovaCallEndKind.NoAnswer, viewModel.state.endScreen?.kind)
            assertNull(viewModel.state.endScreen?.durationMs)
        }

    @Test
    fun `given a hang-up via notification or Telecom, when the call closes, then no end screen shows`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.LOCAL, localEnd = true))
                .withLastCallClosed()
                .arrange()
            advanceUntilIdle()

            assertTrue { viewModel.state.flowState is OutgoingCallState.FlowState.CallClosed }
            assertNull(viewModel.state.endScreen)
        }

    @Test
    fun `given a technical error before the answer, when the call closes, then no end screen shows`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.ERROR))
                .withLastCallClosed()
                .arrange()
            advanceUntilIdle()

            assertNull(viewModel.state.endScreen)
        }

    @Test
    fun `given a group call closed unanswered, when it closes, then no end screen shows`() =
        runTest {
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.TIMEOUT, type = Conversation.Type.Group.Regular))
                .withLastCallClosed()
                .arrange()
            advanceUntilIdle()

            assertTrue { viewModel.state.flowState is OutgoingCallState.FlowState.CallClosed }
            assertNull(viewModel.state.endScreen)
        }

    @Test
    fun `given the own hang-up, when the call then reports closed, then no end screen shows`() =
        runTest {
            val closed = MutableStateFlow(false)
            val (_, viewModel) = Arrangement()
                .withObserveOutgoingCallReturning(listOf(call))
                .withEndingCall()
                .withStartCallSucceeding()
                .withEndInfo(endInfo(NovaCallEndCause.TIMEOUT))
                .withLastCallClosedFlow(closed)
                .arrange()
            advanceUntilIdle()

            viewModel.hangUpCall()
            advanceUntilIdle()
            closed.value = true
            advanceUntilIdle()

            assertNull(viewModel.state.endScreen)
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

        var novaCallEndInfo: NovaCallEndInfo? = null

        val dummyConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

        val outgoingCallViewModel by lazy {
            OutgoingCallViewModel(
                conversationId = dummyConversationId,
                observeEstablishedCalls = establishedCalls,
                observeOutgoingCall = observeOutgoingCall,
                startCall = startCall,
                endCall = endCall,
                isLastCallClosed = isLastCallClosed,
                getNovaCallEndInfo = GetNovaCallEndInfoUseCase { _, _ -> novaCallEndInfo },
                callRinger = callRinger,
                currentAccount = UserId("self", "domain"),
                currentTimeProvider = CurrentTimeProvider { Instant.fromEpochMilliseconds(NOW_MS) },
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

        fun withEndInfo(info: NovaCallEndInfo?) = apply {
            novaCallEndInfo = info
        }

        fun withLastCallClosed() = apply {
            coEvery { isLastCallClosed.invoke(any(), any()) } returns flowOf(true)
            every { callRinger.stop() } returns Unit
        }

        fun withLastCallClosedFlow(closed: MutableStateFlow<Boolean>) = apply {
            coEvery { isLastCallClosed.invoke(any(), any()) } returns closed
            every { callRinger.stop() } returns Unit
        }

        fun arrange() = this to outgoingCallViewModel
    }

    companion object {
        private const val NOW_MS = 1_000_000L

        fun endInfo(
            cause: NovaCallEndCause?,
            type: Conversation.Type = Conversation.Type.OneOnOne,
            localEnd: Boolean = false,
        ) = NovaCallEndInfo(
            attemptId = "attempt-1",
            conversationType = type,
            callStatus = CallStatus.CLOSED,
            callerId = UserId("self", "domain"),
            establishedTime = null,
            endCause = cause,
            localEnd = localEnd,
            endedTime = null,
            answeredElsewhere = false,
            storedAsMissed = false,
        )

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
