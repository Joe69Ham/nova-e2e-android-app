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
import com.wire.android.framework.TestConversationDetails
import com.wire.android.framework.TestUser
import com.wire.android.mapper.UserTypeMapper
import com.wire.android.ui.calling.common.SharedCallingViewActions
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.common.novaHaloCameraShown
import com.wire.android.ui.calling.common.novaHaloIncomingOneToOneVideo
import com.wire.android.ui.calling.incoming.novaHaloStandardAnswerType
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.usecase.HangUpCallUseCase
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.call.Participant
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.type.UserType
import com.wire.kalium.logic.data.user.type.UserTypeInfo
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
import com.wire.kalium.logic.feature.call.usecase.FlipToBackCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.FlipToFrontCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveLastActiveCallWithSortedParticipantsUseCase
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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

            coVerify(exactly = 1) { arrangement.hangUpCall(any()) }
            assertEquals(SharedCallingViewActions.HungUpCall(conversationId), awaitItem())
        }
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
    fun `given incoming video with a camera wish, when the call connects, then start the camera only once established`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            val wished = call.copy(
                status = CallStatus.INCOMING,
                isIncoming = true,
                isIncomingVideo = true,
                cameraRequested = true,
                isCameraOn = false,
            )

            arrangement.callFlow.emit(wished)
            advanceUntilIdle()
            arrangement.callFlow.emit(wished.copy(status = CallStatus.ANSWERED))
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false

            arrangement.callFlow.emit(wished.copy(status = CallStatus.ESTABLISHED))
            advanceUntilIdle()
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }

            arrangement.callFlow.emit(wished.copy(status = CallStatus.ESTABLISHED, isCameraOn = true, cameraRequested = false))
            advanceUntilIdle()
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
        }

    @Test
    fun `given an already established incoming video wish, when the ongoing screen opens, then start the camera once`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val established = call.copy(
                status = CallStatus.ESTABLISHED,
                isIncoming = true,
                isIncomingVideo = true,
                cameraRequested = true,
                isCameraOn = false,
            )
            arrangement.callFlow.emit(established)
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }

            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given incoming video answered as audio only, when the call connects, then the camera never starts`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            sharedCallingViewModel.rememberIncomingCamera(requested = false)
            val audioOnly = call.copy(
                status = CallStatus.INCOMING,
                isIncoming = true,
                isIncomingVideo = true,
                cameraRequested = false,
                isCameraOn = false,
            )

            arrangement.callFlow.emit(audioOnly)
            advanceUntilIdle()
            arrangement.callFlow.emit(audioOnly.copy(status = CallStatus.ANSWERED))
            advanceUntilIdle()
            arrangement.callFlow.emit(audioOnly.copy(status = CallStatus.ESTABLISHED))
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
        }

    @Test
    fun `given an outgoing call that is still ringing, when toggling video, then start the camera immediately`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(
                isCameraOn = false,
                isIncoming = false,
                callStatus = CallStatus.STARTED,
            )

            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo true
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 0) { arrangement.updateVideoState.rememberCameraRequest(any(), any(), any()) }
        }

    @Test
    fun `given an incoming call before it connects, when toggling video, then store the wish and do not start the camera`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(
                isIncoming = true,
                callStatus = CallStatus.INCOMING,
                isCameraOn = false,
                cameraRequested = false,
            )

            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo true
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), true, any()) }

            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(callStatus = CallStatus.ANSWERED)
            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given an established incoming call, when toggling video, then send the camera state`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.callState = sharedCallingViewModel.callState.copy(
                isIncoming = true,
                callStatus = CallStatus.ESTABLISHED,
                isCameraOn = false,
            )

            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 0) { arrangement.updateVideoState.rememberCameraRequest(any(), any(), any()) }
        }

    @Test
    fun `given a camera wish, when the call view is minimized, then the camera does not start`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = false, keyguardLocked = false)
            val wished = incomingVideoWish(CallStatus.ESTABLISHED)

            arrangement.callFlow.emit(wished)
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 0) { arrangement.updateVideoState.rememberCameraRequest(any(), any(), any()) }
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo true
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
        }

    @Test
    fun `given a camera wish, when the call view is locked, then the camera does not start`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = true)

            arrangement.callFlow.emit(incomingVideoWish(CallStatus.ESTABLISHED))
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 0) { arrangement.updateVideoState.rememberCameraRequest(any(), any(), any()) }
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo true
        }

    @Test
    fun `given a camera wish, when the user hangs up, then the wish is dropped and the camera never starts`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = false, keyguardLocked = false)
            val wished = incomingVideoWish(CallStatus.ESTABLISHED)
            arrangement.callFlow.emit(wished)
            advanceUntilIdle()

            sharedCallingViewModel.hangUpCall()
            advanceUntilIdle()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            arrangement.callFlow.emit(wished)
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            // Hang-up clears the wish, and the stale emission while the call is still ending clears it again.
            coVerify(exactly = 2) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
            coVerify(exactly = 1) { arrangement.hangUpCall(any()) }
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
        }

    @Test
    fun `given a minimized camera wish, when the call view returns, then the camera starts once`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = false, keyguardLocked = false)
            arrangement.callFlow.emit(incomingVideoWish(CallStatus.ESTABLISHED))
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }

            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
        }

    @Test
    fun `given a camera wish, when that call ends, then a later call does not reuse it`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            arrangement.callFlow.emit(incomingVideoWish(CallStatus.ANSWERED))
            arrangement.callFlow.emit(incomingVideoWish(CallStatus.CLOSED))
            advanceUntilIdle()
            arrangement.callFlow.emit(incomingVideoWish(CallStatus.ESTABLISHED).copy(cameraRequested = false))
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given ringing audio with a camera wish, when it is accepted, then video starts only once established`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            val ringing = incomingAudio(CallStatus.INCOMING)

            arrangement.callFlow.emit(ringing)
            advanceUntilIdle()
            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo true
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false
            novaHaloCameraShown(
                cameraOn = sharedCallingViewModel.callState.isCameraOn,
                cameraRequested = sharedCallingViewModel.callState.cameraRequested,
                established = false,
            ) shouldBeEqualTo true
            novaHaloStandardAnswerType(
                isCameraOn = sharedCallingViewModel.callState.isCameraOn,
                cameraRequested = sharedCallingViewModel.callState.cameraRequested,
            ) shouldBeEqualTo AnswerCallType.VIDEO
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), any()) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), true, any()) }

            arrangement.callFlow.emit(ringing.copy(status = CallStatus.ANSWERED, cameraRequested = true))
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            sharedCallingViewModel.callState.isCameraOn shouldBeEqualTo false

            arrangement.callFlow.emit(ringing.copy(status = CallStatus.ESTABLISHED, cameraRequested = true))
            advanceUntilIdle()
            coVerify(exactly = 1) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given a camera wish, when that attempt is discarded, then a later established emission does not start the camera`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            val ringing = incomingAudio(CallStatus.INCOMING)
            arrangement.callFlow.emit(ringing)
            advanceUntilIdle()
            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            sharedCallingViewModel.discardUnconfirmedCameraWish()
            advanceUntilIdle()

            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
            novaHaloStandardAnswerType(
                isCameraOn = false,
                cameraRequested = sharedCallingViewModel.callState.cameraRequested,
            ) shouldBeEqualTo null
            arrangement.callFlow.emit(ringing.copy(status = CallStatus.ESTABLISHED, cameraRequested = true))
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(atLeast = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given a camera wish, when a new call in the same conversation arrives, then the old wish is gone`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            val ringing = incomingAudio(CallStatus.INCOMING)
            arrangement.callFlow.emit(ringing)
            advanceUntilIdle()
            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()

            arrangement.callFlow.emit(null)
            advanceUntilIdle()
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false

            val next = ringing.copy(cameraRequested = true)
            arrangement.callFlow.emit(next)
            advanceUntilIdle()
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
            novaHaloStandardAnswerType(
                isCameraOn = sharedCallingViewModel.callState.isCameraOn,
                cameraRequested = sharedCallingViewModel.callState.cameraRequested,
            ) shouldBeEqualTo null

            arrangement.callFlow.emit(next.copy(status = CallStatus.ESTABLISHED))
            advanceUntilIdle()
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(atLeast = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, any()) }
        }

    @Test
    fun `given a group video call, when the conversation type arrives after the call, then the buttons stay off the 1 to 1 row`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            val before = sharedCallingViewModel.callState
            assertEquals(ConversationTypeForCall.OneOnOne, before.conversationTypeForCall)
            assertFalse(before.conversationTypeKnown)
            assertFalse(
                novaHaloIncomingOneToOneVideo(
                    isIncomingVideo = true,
                    oneToOne = true,
                    conversationTypeKnown = before.conversationTypeKnown,
                ),
            )

            val group = call.copy(
                status = CallStatus.INCOMING,
                isIncoming = true,
                isIncomingVideo = true,
                conversationType = Conversation.Type.Group.Regular,
                callInstanceId = "group-call",
            )
            arrangement.callFlow.emit(group)
            advanceUntilIdle()

            val offered = sharedCallingViewModel.callState
            assertEquals(ConversationTypeForCall.Conference, offered.conversationTypeForCall)
            assertTrue(offered.conversationTypeKnown)
            assertTrue(offered.isIncomingVideo)
            assertEquals("group-call", offered.callInstanceId)
            assertFalse(oneToOneVideoRow(offered))

            arrangement.detailsFlow.emit(
                ObserveConversationDetailsUseCase.Result.Success(TestConversationDetails.GROUP),
            )
            advanceUntilIdle()

            val withDetails = sharedCallingViewModel.callState
            assertEquals(ConversationTypeForCall.Conference, withDetails.conversationTypeForCall)
            assertTrue(withDetails.conversationTypeKnown)
            assertFalse(oneToOneVideoRow(withDetails))

            val (oneArrangement, oneToOneViewModel) = Arrangement().arrange()
            oneArrangement.callFlow.emit(
                call.copy(
                    status = CallStatus.INCOMING,
                    isIncoming = true,
                    isIncomingVideo = true,
                    conversationType = Conversation.Type.OneOnOne,
                    callInstanceId = "one-call",
                ),
            )
            advanceUntilIdle()
            val oneState = oneToOneViewModel.callState
            assertEquals(ConversationTypeForCall.OneOnOne, oneState.conversationTypeForCall)
            assertTrue(oneState.conversationTypeKnown)
            assertTrue(oneToOneVideoRow(oneState))
        }

    @Test
    fun `given a camera wish, when the next call in the same conversation replaces it without a gap, then the wish does not start`() =
        runTest(dispatchers.main()) {
            val (arrangement, sharedCallingViewModel) = Arrangement().arrange()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            val first = incomingAudio(CallStatus.INCOMING).copy(callInstanceId = "first")
            arrangement.callFlow.emit(first)
            advanceUntilIdle()
            sharedCallingViewModel.toggleVideo()
            advanceUntilIdle()
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo true
            coVerify(exactly = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), true, "first") }

            val second = first.copy(callInstanceId = "second", cameraRequested = true)
            arrangement.callFlow.emit(second)
            advanceUntilIdle()
            sharedCallingViewModel.callState.cameraRequested shouldBeEqualTo false
            sharedCallingViewModel.callState.callInstanceId shouldBeEqualTo "second"
            novaHaloStandardAnswerType(
                isCameraOn = sharedCallingViewModel.callState.isCameraOn,
                cameraRequested = sharedCallingViewModel.callState.cameraRequested,
            ) shouldBeEqualTo null

            arrangement.callFlow.emit(second.copy(status = CallStatus.ESTABLISHED))
            advanceUntilIdle()
            sharedCallingViewModel.onCallViewForeground(resumed = true, keyguardLocked = false)
            advanceUntilIdle()

            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STARTED) }
            coVerify(exactly = 0) { arrangement.updateVideoState(any(), VideoState.STOPPED) }
            coVerify(atLeast = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, "second") }
            coVerify(atLeast = 1) { arrangement.updateVideoState.rememberCameraRequest(any(), false, "first") }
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
        lateinit var setUIRotationUseCase: SetUIRotationUseCase

        @MockK
        lateinit var view: View

        @MockK
        lateinit var userTypeMapper: UserTypeMapper

        val callFlow = MutableSharedFlow<Call?>()
        val detailsFlow = MutableSharedFlow<ObserveConversationDetailsUseCase.Result>()

        init {
            MockKAnnotations.init(this, relaxed = true)
            coEvery { observeLastActiveCall.invoke(any()) } returns callFlow
            coEvery { observeConversationDetails.invoke(any()) } returns detailsFlow
            coEvery { observeSpeaker.invoke() } returns emptyFlow()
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
        private fun incomingAudio(status: CallStatus) = call.copy(
            status = status,
            isIncoming = true,
            isIncomingVideo = false,
            cameraRequested = false,
            isCameraOn = false,
        )

        private fun incomingVideoWish(status: CallStatus) = call.copy(
            status = status,
            isIncoming = true,
            isIncomingVideo = true,
            cameraRequested = true,
            isCameraOn = false,
        )

        private fun oneToOneVideoRow(state: CallState): Boolean = novaHaloIncomingOneToOneVideo(
            isIncomingVideo = state.isIncomingVideo,
            oneToOne = state.conversationTypeForCall == ConversationTypeForCall.OneOnOne,
            conversationTypeKnown = state.conversationTypeKnown,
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
    }
}
