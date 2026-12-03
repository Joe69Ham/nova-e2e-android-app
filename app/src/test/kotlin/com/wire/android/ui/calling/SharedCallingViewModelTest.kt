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

package com.wire.android.ui.calling

import android.view.Surface
import android.view.View
import app.cash.turbine.test
import com.wire.android.assertions.shouldBeEqualTo
import com.wire.android.config.CoroutineTestExtension
import com.wire.android.config.TestDispatcherProvider
import com.wire.android.framework.TestUser
import com.wire.android.mapper.UserTypeMapper
import com.wire.android.ui.calling.common.CallTermination
import com.wire.android.ui.calling.common.SharedCallingViewActions
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.incoming.incomingAnswerEnablesCamera
import com.wire.android.ui.calling.usecase.HangUpCallUseCase
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.Participant
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.type.UserType
import com.wire.kalium.logic.data.user.type.UserTypeInfo
import com.wire.kalium.logic.feature.call.usecase.FlipToBackCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.FlipToFrontCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata
import com.wire.kalium.logic.feature.call.usecase.ObserveLastActiveCallWithSortedParticipantsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveRecentlyEndedCallMetadataUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveSpeakerUseCase
import com.wire.kalium.logic.feature.call.usecase.SetUIRotationUseCase
import com.wire.kalium.logic.feature.call.usecase.SetVideoPreviewUseCase
import com.wire.kalium.logic.feature.call.usecase.TurnLoudSpeakerOffUseCase
import com.wire.kalium.logic.feature.call.usecase.TurnLoudSpeakerOnUseCase
import com.wire.kalium.logic.feature.call.usecase.UnMuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.video.UpdateVideoStateUseCase
import com.wire.kalium.logic.feature.conversation.ObserveConversationDetailsUseCase
import com.wire.kalium.logic.util.PlatformRotation
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import io.mockk.returnsMany
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(CoroutineTestExtension::class)
class SharedCallingViewModelTest {
    private val dispatchers = TestDispatcherProvider()

    @Test
    fun `given isMuted value is null, when toggling microphone, then do not update microphone state`() =
        runTest(dispatchers.main()) {
            val (_, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isMuted = null)

            sharedCallingViewModel.toggleMute()

            sharedCallingViewModel.callState.isMuted shouldBeEqualTo null
        }

    @Test
    fun `given an un-muted call, when toggling microphone, then mute the call`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isMuted = false)

        sharedCallingViewModel.toggleMute()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.muteCall(any()) }
        sharedCallingViewModel.callState.isMuted shouldBeEqualTo true
    }

    @Test
    fun `given a muted call, when toggling microphone, then un-mute the call`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isMuted = true)

        sharedCallingViewModel.toggleMute()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.unMuteCall(any()) }
        sharedCallingViewModel.callState.isMuted shouldBeEqualTo false
    }

    @Test
    fun `given user on a preview screen, when muting microphone, then mute the call with false param`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isMuted = false)

            sharedCallingViewModel.toggleMute(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.muteCall(any(), false) }
            sharedCallingViewModel.callState.isMuted shouldBeEqualTo true
        }

    @Test
    fun `given user on a preview screen, when un-muting microphone, then un-mute the call with false param`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isMuted = true)

            sharedCallingViewModel.toggleMute(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.unMuteCall(any(), false) }
            sharedCallingViewModel.callState.isMuted shouldBeEqualTo false
        }

    @Test
    fun `given front facing camera, when flipping it, then switch to back camera`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isOnFrontCamera = true)

        sharedCallingViewModel.flipCamera()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.flipToBackCamera(any()) }
        sharedCallingViewModel.callState.isOnFrontCamera shouldBeEqualTo false
    }

    @Test
    fun `given back facing camera, when flipping it, then switch to front camera`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isOnFrontCamera = false)

        sharedCallingViewModel.flipCamera()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.flipToFrontCamera(any()) }
        sharedCallingViewModel.callState.isOnFrontCamera shouldBeEqualTo true
    }

    @Test
    fun `given camera is turned on, when toggling video, then turn off video`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = true)

        sharedCallingViewModel.toggleVideo()
        advanceUntilIdle()

        sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
        coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
    }

    @Test
    fun `given incoming video, when answering audio only, then video is stopped before answering`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = true)
        var stoppedBeforeAnswer = false

        sharedCallingViewModel.setCameraThen(false) {
            stoppedBeforeAnswer = !sharedCallingViewModel.callState.isCameraOn
        }
        advanceUntilIdle()

        stoppedBeforeAnswer shouldBeEqualTo true
        coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
    }

    @Test
    fun `given a camera wish, when a stale snapshot arrives, then the wish stays until kalium agrees`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = true)

            sharedCallingViewModel.setCameraThen(false) { }
            advanceUntilIdle()

            arrangement.callFlow.emit(call.copy(isCameraOn = true))
            advanceUntilIdle()
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false

            arrangement.callFlow.emit(call.copy(isCameraOn = false))
            advanceUntilIdle()
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false

            arrangement.callFlow.emit(call.copy(isCameraOn = true))
            advanceUntilIdle()
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo true
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
        }

    @Test
    fun `given with video before the microphone, when pinning, then video starts only on setCameraThen`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

            sharedCallingViewModel.pinCamera(true)
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo true
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }

            arrangement.callFlow.emit(call.copy(isCameraOn = false))
            advanceUntilIdle()
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo true

            var answered = false
            sharedCallingViewModel.setCameraThen(sharedCallingViewModel.callState.isCameraOn) { answered = true }
            advanceUntilIdle()

            answered shouldBeEqualTo true
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
        }

    @Test
    fun `given video was pinned, when the camera permission is cancelled, then the answer writes the camera off`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.pinCamera(true)
            var answerSawVideo: Boolean? = null
            coEvery { arrangement.updateVideoState(any(), any()) } coAnswers {
                answerSawVideo = secondArg<VideoState>() == VideoState.STARTED
            }

            // Abbruch der Kamera-Erlaubnis: die ausdrückliche Wahl ist Audio, nicht der gemerkte Wunsch.
            sharedCallingViewModel.setCameraThen(incomingAnswerEnablesCamera(explicitVideoChoice = false)) { }
            advanceUntilIdle()

            answerSawVideo shouldBeEqualTo false
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
        }

    @Test
    fun `given camera already off, when answering audio only, then stopped is still written before answer`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = false)
            var answered = false

            sharedCallingViewModel.setCameraThen(false) { answered = true }
            advanceUntilIdle()

            answered shouldBeEqualTo true
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
        }

    @Test
    fun `given kalium still has video while the ui is off, when audio is chosen, then answer reads the camera as off`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            // Eingehender Videoanruf in Kalium, Snapshot in der UI noch nicht angekommen.
            var kaliumCameraOn = true
            coEvery { arrangement.updateVideoState(any(), any()) } coAnswers {
                kaliumCameraOn = secondArg<VideoState>() == VideoState.STARTED
            }
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = false)
            var answerSawVideo: Boolean? = null

            // Benachrichtigung und „Nur Audio“: keine ausdrückliche Videowahl.
            sharedCallingViewModel.setCameraThen(incomingAnswerEnablesCamera(explicitVideoChoice = false)) {
                // Das tut AnswerCallUseCase: isCameraOn des Anrufs lesen, nicht den UI-Stand.
                answerSawVideo = kaliumCameraOn
            }
            advanceUntilIdle()

            answerSawVideo shouldBeEqualTo false
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
        }

    @Test
    fun `given a loaded video snapshot, when the answer is not an explicit video choice, then the camera is stopped`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = true)
            var answerSawVideo: Boolean? = null
            coEvery { arrangement.updateVideoState(any(), any()) } coAnswers {
                answerSawVideo = secondArg<VideoState>() == VideoState.STARTED
            }

            sharedCallingViewModel.setCameraThen(incomingAnswerEnablesCamera(explicitVideoChoice = false)) { }
            advanceUntilIdle()

            answerSawVideo shouldBeEqualTo false
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
        }

    @Test
    fun `given camera is turned off, when toggling video, then turn on video`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
        sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(isCameraOn = false)

        sharedCallingViewModel.toggleVideo()
        advanceUntilIdle()

        sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo true
        coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
    }

    @Test
    fun `given an active call, when the user ends call, then invoke hangUpCall useCase`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

        sharedCallingViewModel.actions.test {
            sharedCallingViewModel.hangUpCall()
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.hangUpCall.beginHangUp(any()) }
            assertEquals(CallTermination.Ended, sharedCallingViewModel.callTermination)
            assertEquals(true, sharedCallingViewModel.callBackAllowed)
            assertEquals(SharedCallingViewActions.HungUpCall(conversationId), awaitItem())
        }
    }

    @Test
    fun `given hang up has not finished, when the user could call back, then the callback stays closed`() =
        runTest(dispatchers.main()) {
            val gate = CompletableDeferred<Boolean>()
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            coEvery { arrangement.hangUpCall.beginHangUp(any()) } returns gate

            sharedCallingViewModel.actions.test {
                sharedCallingViewModel.hangUpCall()
                advanceUntilIdle()

                assertEquals(CallTermination.Ending, sharedCallingViewModel.callTermination)
                assertEquals(false, sharedCallingViewModel.callBackAllowed)
                expectNoEvents()

                sharedCallingViewModel.markRemoteEnded()
                assertEquals(CallTermination.Ending, sharedCallingViewModel.callTermination)

                gate.complete(true)
                advanceUntilIdle()

                assertEquals(CallTermination.Ended, sharedCallingViewModel.callTermination)
                assertEquals(true, sharedCallingViewModel.callBackAllowed)
                assertEquals(SharedCallingViewActions.HungUpCall(conversationId), awaitItem())
            }
        }

    @Test
    fun `given hang up fails, when the user tries again, then the call can still be ended`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            coEvery { arrangement.hangUpCall.beginHangUp(any()) } returnsMany listOf(
                CompletableDeferred(false),
                CompletableDeferred(true),
            )

            sharedCallingViewModel.actions.test {
                sharedCallingViewModel.hangUpCall()
                advanceUntilIdle()

                assertEquals(CallTermination.Live, sharedCallingViewModel.callTermination)
                assertEquals(false, sharedCallingViewModel.callBackAllowed)
                expectNoEvents()

                sharedCallingViewModel.hangUpCall()
                advanceUntilIdle()

                assertEquals(CallTermination.Ended, sharedCallingViewModel.callTermination)
                assertEquals(true, sharedCallingViewModel.callBackAllowed)
                assertEquals(SharedCallingViewActions.HungUpCall(conversationId), awaitItem())
            }
            coVerify(exactly = 2) { arrangement.hangUpCall.beginHangUp(any()) }
        }

    @Test
    fun `given a call, when setVideoPreview is called, then set the video preview`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

        sharedCallingViewModel.setVideoPreview(arrangement.view)
        advanceUntilIdle()

        coVerify(exactly = 2) { arrangement.setVideoPreview(any(), any()) }
    }

    @Test
    fun `given a call, when clearVideoPreview is called, then clear view`() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

        sharedCallingViewModel.clearVideoPreview()
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.setVideoPreview(any(), any()) }
    }

    @Test
    fun givenActiveCall_whenCallStateChanges_thenCallStateIsUpdated() = runTest(dispatchers.main()) {
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

        arrangement.callFlow.emit(call.copy(status = CallStatus.ANSWERED, participants = emptyList()))
        advanceUntilIdle()
        sharedCallingViewModel.callState.conversationId shouldBeEqualTo call.conversationId
        sharedCallingViewModel.callState.callStatus shouldBeEqualTo CallStatus.ANSWERED

        arrangement.callFlow.emit(call.copy(status = CallStatus.ESTABLISHED, participants = listOf(selfParticipant)))
        advanceUntilIdle()
        sharedCallingViewModel.callState.conversationId shouldBeEqualTo call.conversationId
        sharedCallingViewModel.callState.callStatus shouldBeEqualTo CallStatus.ESTABLISHED
    }

    @Test
    fun `given an established call, when a later snapshot drops the time, then the talk time stays`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val connectedAt = Instant.fromEpochMilliseconds(1_700_000_000_000)

            arrangement.callFlow.emit(call.copy(status = CallStatus.ESTABLISHED, establishedTime = connectedAt))
            advanceUntilIdle()
            arrangement.callFlow.emit(call.copy(status = CallStatus.ESTABLISHED, establishedTime = null))
            advanceUntilIdle()

            sharedCallingViewModel.callState.establishedTime shouldBeEqualTo connectedAt
        }

    @Test
    fun `given a finished call, when a new call starts ringing, then the previous talk time is cleared`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val connectedAt = Instant.fromEpochMilliseconds(1_700_000_000_000)

            arrangement.callFlow.emit(call.copy(status = CallStatus.ESTABLISHED, establishedTime = connectedAt))
            advanceUntilIdle()
            arrangement.callFlow.emit(call.copy(status = CallStatus.STARTED, establishedTime = null))
            advanceUntilIdle()

            assertEquals(null, sharedCallingViewModel.callState.establishedTime)
        }

    @Test
    fun `given the call was connected, when kalium emits null, then the detail is the talk time at that moment`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val connectedAt = 1_700_000_000_000L
            sharedCallingViewModel.callClock = { connectedAt + 35_000L }
            arrangement.callFlow.emit(
                call.copy(
                    status = CallStatus.ESTABLISHED,
                    establishedTime = Instant.fromEpochMilliseconds(connectedAt),
                )
            )
            advanceUntilIdle()
            arrangement.callFlow.emit(null)
            advanceUntilIdle()
            sharedCallingViewModel.callClock = { connectedAt + 90_000L }

            assertEquals("00:35", sharedCallingViewModel.captureEndedTalk())
            assertEquals("00:35", sharedCallingViewModel.awaitEndedTalkDetail())
        }

    @Test
    fun `given a connected call under one second, when the end is read again later, then it stays 00_00`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val connectedAt = 1_700_000_000_000L
            sharedCallingViewModel.callClock = { connectedAt + 400L }
            arrangement.callFlow.emit(
                call.copy(
                    status = CallStatus.ESTABLISHED,
                    establishedTime = Instant.fromEpochMilliseconds(connectedAt),
                )
            )
            advanceUntilIdle()
            arrangement.callFlow.emit(null)
            advanceUntilIdle()

            val first = sharedCallingViewModel.captureEndedTalk()
            sharedCallingViewModel.callClock = { connectedAt + 2_500L }
            val second = sharedCallingViewModel.awaitEndedTalkDetail()

            assertEquals("00:00", first)
            assertEquals("00:00", second)
        }

    @Test
    fun `given hang up is tapped early, when end call returns later, then the duration ends at the return`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val connectedAt = 1_700_000_000_000L
            var now = connectedAt + 10_000L
            sharedCallingViewModel.callClock = { now }
            arrangement.callFlow.emit(
                call.copy(
                    status = CallStatus.ESTABLISHED,
                    establishedTime = Instant.fromEpochMilliseconds(connectedAt),
                )
            )
            advanceUntilIdle()
            coEvery { arrangement.hangUpCall.beginHangUp(any()) } coAnswers {
                now = connectedAt + 40_000L
                CompletableDeferred(true)
            }

            sharedCallingViewModel.hangUpCall()
            advanceUntilIdle()

            assertEquals("00:40", sharedCallingViewModel.captureEndedTalk())
        }

    @Test
    fun `given the screen is restored, when the end event matches this call, then its duration is shown`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            advanceUntilIdle()

            arrangement.endedFlow.emit(endedMetadata(durationSeconds = 35L, conversationId = conversationId))
            advanceUntilIdle()

            assertEquals("00:35", sharedCallingViewModel.captureEndedTalk())
        }

    @Test
    fun `given the call never connected, when it ends, then there is no 00_00 duration`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            advanceUntilIdle()

            arrangement.endedFlow.emit(endedMetadata(durationSeconds = 0L, conversationId = conversationId))
            advanceUntilIdle()

            assertEquals(null, sharedCallingViewModel.awaitEndedTalkDetail())
        }

    @Test
    fun `given the screen is restoring, when only an unscoped end event has a duration, then no duration is shown`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            advanceUntilIdle()

            arrangement.endedFlow.emit(endedMetadata(durationSeconds = 3723L))
            advanceUntilIdle()

            assertEquals(null, sharedCallingViewModel.awaitEndedTalkDetail())
        }

    @Test
    fun `given two unscoped end events, when the screen restores, then neither duration is shown`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            advanceUntilIdle()

            arrangement.endedFlow.emit(endedMetadata(durationSeconds = 3723L))
            arrangement.endedFlow.emit(endedMetadata(durationSeconds = 35L))
            advanceUntilIdle()

            assertEquals(null, sharedCallingViewModel.awaitEndedTalkDetail())
            assertEquals(null, sharedCallingViewModel.captureEndedTalk())
        }

    @Test
    fun `given a call, when rotation changes, then set the new UI rotation`() = runTest(dispatchers.main()) {
        // given
        val (arrangement, sharedCallingViewModel) = Arrangement().arrange()

        // when
        sharedCallingViewModel.setUIRotation(Surface.ROTATION_90)
        advanceUntilIdle()

        // then
        coVerify(exactly = 1) {
            arrangement.setUIRotationUseCase(eq(PlatformRotation(Surface.ROTATION_90)))
        }
    }

    inner class Arrangement {
        @MockK
        lateinit var observeLastActiveCall: ObserveLastActiveCallWithSortedParticipantsUseCase

        @MockK
        lateinit var hangUpCall: HangUpCallUseCase

        @MockK
        lateinit var muteCall: MuteCallUseCase

        @MockK
        lateinit var unMuteCall: UnMuteCallUseCase

        @MockK
        lateinit var observeConversationDetails: ObserveConversationDetailsUseCase

        @MockK
        lateinit var setVideoPreview: SetVideoPreviewUseCase

        @MockK
        lateinit var updateVideoState: UpdateVideoStateUseCase

        @MockK
        lateinit var turnLoudSpeakerOff: TurnLoudSpeakerOffUseCase

        @MockK
        lateinit var turnLoudSpeakerOn: TurnLoudSpeakerOnUseCase

        @MockK
        lateinit var flipToBackCamera: FlipToBackCameraUseCase

        @MockK
        lateinit var flipToFrontCamera: FlipToFrontCameraUseCase

        @MockK
        lateinit var observeSpeaker: ObserveSpeakerUseCase

        @MockK
        lateinit var observeRecentlyEndedCallMetadata: ObserveRecentlyEndedCallMetadataUseCase

        @MockK
        lateinit var setUIRotationUseCase: SetUIRotationUseCase

        @MockK
        lateinit var view: View

        @MockK
        lateinit var userTypeMapper: UserTypeMapper

        val callFlow = MutableSharedFlow<Call?>()
        val endedFlow = MutableSharedFlow<RecentlyEndedCallMetadata>(extraBufferCapacity = 1)

        init {
            MockKAnnotations.init(this, relaxed = true)
            coEvery { hangUpCall.beginHangUp(any()) } returns CompletableDeferred(true)
            coEvery { observeLastActiveCall.invoke(any()) } returns callFlow
            coEvery { observeConversationDetails.invoke(any()) } returns emptyFlow()
            coEvery { observeSpeaker.invoke() } returns emptyFlow()
            coEvery { observeRecentlyEndedCallMetadata.invoke() } returns endedFlow
        }

        fun arrange() = this to SharedCallingViewModel(
            conversationId = conversationId,
            conversationDetails = observeConversationDetails,
            observeLastActiveCallWithSortedParticipants = observeLastActiveCall,
            hangUpCall = hangUpCall,
            muteCall = muteCall,
            flipToFrontCamera = flipToFrontCamera,
            flipToBackCamera = flipToBackCamera,
            unMuteCall = unMuteCall,
            setVideoPreview = setVideoPreview,
            setUIRotationUseCase = setUIRotationUseCase,
            updateVideoState = updateVideoState,
            turnLoudSpeakerOff = turnLoudSpeakerOff,
            turnLoudSpeakerOn = turnLoudSpeakerOn,
            observeSpeaker = observeSpeaker,
            observeRecentlyEndedCallMetadata = observeRecentlyEndedCallMetadata,
            userTypeMapper = userTypeMapper,
            dispatchers = dispatchers,
        )
    }

    companion object {
        private val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        private val currentClientId = ClientId("current_client_id")
        private val call = Call(
            conversationId = conversationId,
            status = CallStatus.ESTABLISHED,
            isMuted = true,
            isCameraOn = false,
            isCbrEnabled = false,
            callerId = TestUser.SELF_USER_ID,
            conversationName = "User Name",
            conversationType = Conversation.Type.OneOnOne,
            callerName = "otherUsername",
            callerTeamName = "team_1",
        )
        private val selfParticipant = Participant(
            id = TestUser.SELF_USER_ID,
            clientId = currentClientId.value,
            isMuted = true,
            isCameraOn = false,
            isSharingScreen = false,
            hasEstablishedAudio = true,
            name = "User Name",
            avatarAssetId = null,
            userType = UserTypeInfo.Regular(UserType.ADMIN),
            isSpeaking = false,
            accentId = 0,
        )

        private fun endedMetadata(
            durationSeconds: Long,
            conversationId: ConversationId? = null,
        ) = RecentlyEndedCallMetadata(
            callEndReason = 0,
            callDetails = RecentlyEndedCallMetadata.CallDetails(
                isCallScreenShare = false,
                screenShareDurationInSeconds = 0L,
                callScreenShareUniques = 0,
                isOutgoingCall = true,
                callDurationInSeconds = durationSeconds,
                callParticipantsCount = 2,
                conversationServices = 0,
                callAVSwitchToggle = false,
                callVideoEnabled = false,
            ),
            conversationDetails = RecentlyEndedCallMetadata.ConversationDetails(
                conversationType = Conversation.Type.OneOnOne,
                conversationSize = 2,
                conversationGuests = 0,
                conversationGuestsPro = 0,
            ),
            isTeamMember = false,
            conversationId = conversationId,
        )
    }
}
