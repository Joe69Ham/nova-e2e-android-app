/*
 * Wire
 * Copyright (C) 2025 Wire Swiss GmbH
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

package com.wire.android.ui.calling.common

import com.wire.kalium.logic.data.user.UserId
import com.wire.android.di.CurrentAccount
import com.wire.kalium.logic.feature.call.usecase.CancelCameraOnConnectUseCase
import com.wire.kalium.logic.feature.call.usecase.RequestCameraOnConnectUseCase
import com.wire.kalium.logic.feature.call.usecase.ConsumeCameraOnConnectUseCase
import com.wire.kalium.logic.data.call.CallStatus
import android.view.View
import androidx.camera.core.impl.ImageOutputConfig.RotationValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.wire.android.appLogger
import com.wire.android.mapper.UserTypeMapper
import com.wire.android.model.ImageAsset
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.getConversationName
import com.wire.android.ui.calling.usecase.HangUpCallUseCase
import com.wire.android.ui.common.ActionsViewModel
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.conversation.ConversationDetails
import com.wire.kalium.logic.data.id.ConversationId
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
import com.wire.kalium.logic.util.PlatformView
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import com.wire.android.di.metro.WireAssistedViewModelBinding
import com.wire.android.ui.calling.CallingManualViewModelFactoryGroup

@Suppress("LongParameterList", "TooManyFunctions")
@WireAssistedViewModelBinding(CallingManualViewModelFactoryGroup::class)
class SharedCallingViewModel @AssistedInject constructor(
    @Assisted val conversationId: ConversationId,
    @CurrentAccount private val selfUserId: UserId,
    private val conversationDetails: ObserveConversationDetailsUseCase,
    private val observeLastActiveCallWithSortedParticipants: ObserveLastActiveCallWithSortedParticipantsUseCase,
    private val hangUpCall: HangUpCallUseCase,
    private val muteCall: MuteCallUseCase,
    private val unMuteCall: UnMuteCallUseCase,
    private val updateVideoState: UpdateVideoStateUseCase,
    private val setVideoPreview: SetVideoPreviewUseCase,
    private val setUIRotationUseCase: SetUIRotationUseCase,
    private val turnLoudSpeakerOff: TurnLoudSpeakerOffUseCase,
    private val turnLoudSpeakerOn: TurnLoudSpeakerOnUseCase,
    private val flipToFrontCamera: FlipToFrontCameraUseCase,
    private val flipToBackCamera: FlipToBackCameraUseCase,
    private val observeSpeaker: ObserveSpeakerUseCase,
    private val userTypeMapper: UserTypeMapper,
    private val dispatchers: DispatcherProvider,
    private val consumeCameraOnConnect: ConsumeCameraOnConnectUseCase,
    private val requestCameraOnConnect: RequestCameraOnConnectUseCase,
    private val cancelCameraOnConnect: CancelCameraOnConnectUseCase,
) : ActionsViewModel<SharedCallingViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): SharedCallingViewModel
    }

    var callState by mutableStateOf(CallState(conversationId))

    init {
        viewModelScope.launch {
            val callSharedFlow = observeLastActiveCallWithSortedParticipants(conversationId)
                .flowOn(dispatchers.default()).shareIn(this, started = SharingStarted.Lazily)

            launch {
                observeConversationDetails(this)
            }
            launch {
                observeCallState(callSharedFlow)
            }
            launch {
                observeOnSpeaker(this)
            }
        }
    }

    private suspend fun observeConversationDetails(coroutineScope: CoroutineScope) {
        conversationDetails(conversationId = conversationId)
            .filterIsInstance<ObserveConversationDetailsUseCase.Result.Success>() // TODO handle StorageFailure
            .map { it.conversationDetails }
            .flowOn(dispatchers.default())
            .shareIn(coroutineScope, SharingStarted.WhileSubscribed(1))
            .collect { details ->
                callState = when (details) {
                    is ConversationDetails.Group -> {
                        callState.copy(
                            conversationName = getConversationName(details.conversation.name),
                            conversationTypeForCall = ConversationTypeForCall.Conference,
                            protocolInfo = details.conversation.protocol,
                            mlsVerificationStatus = details.conversation.mlsVerificationStatus,
                            proteusVerificationStatus = details.conversation.proteusVerificationStatus
                        )
                    }

                    is ConversationDetails.OneOne -> {
                        callState.copy(
                            conversationName = getConversationName(details.otherUser.name),
                            avatarAssetId = details.otherUser.completePicture?.let { assetId ->
                                ImageAsset.UserAvatarAsset(assetId)
                            },
                            conversationTypeForCall = ConversationTypeForCall.OneOnOne,
                            membership = userTypeMapper.toMembership(details.otherUser.userType),
                            protocolInfo = details.conversation.protocol,
                            mlsVerificationStatus = details.conversation.mlsVerificationStatus,
                            proteusVerificationStatus = details.conversation.proteusVerificationStatus,
                            accentId = details.otherUser.accentId
                        )
                    }

                    else -> throw IllegalStateException("Invalid conversation type")
                }
            }
    }

    private suspend fun observeOnSpeaker(coroutineScope: CoroutineScope) {
        observeSpeaker()
            .flowOn(dispatchers.default())
            .shareIn(coroutineScope, SharingStarted.WhileSubscribed(1))
            .collectLatest {
                callState = callState.copy(isSpeakerOn = it)
            }
    }

    private suspend fun observeCallState(sharedFlow: SharedFlow<Call?>) {
        sharedFlow
            .collectLatest { call ->
                if (call == null) {
                    // The call is gone: nothing may start a camera on the strength of the old state.
                    callState = callState.copy(
                        callStatus = CallStatus.CLOSED,
                        isCameraOn = false,
                        cameraOnConnect = false,
                        attemptId = "",
                    )
                    return@collectLatest
                }
                callState = callState.copy(
                    callStatus = call.status,
                    callerName = call.callerName,
                    isMuted = call.isMuted,
                    isCameraOn = call.isCameraOn,
                    isVideoCall = call.isVideoCall,
                    isIncomingCall = call.callerId != selfUserId,
                    cameraOnConnect = call.cameraOnConnect,
                    attemptId = call.attemptId,
                    isCbrEnabled = call.isCbrEnabled && call.conversationType == Conversation.Type.OneOnOne
                )
                applyCameraOnConnect(call.status)
            }
    }

    /**
     * "Mit Video" on the incoming screen: the camera starts only now that the call is connected (R9e). The choice
     * lives on that call in kalium and is consumed there once, so a later call can never inherit it.
     */
    private suspend fun applyCameraOnConnect(status: CallStatus) {
        if (status == CallStatus.ESTABLISHED && consumeCameraOnConnect(conversationId) && !callState.isCameraOn) {
            appLogger.i("SharedCallingViewModel: call connected, switching the camera on as chosen")
            // kalium set the camera flag of exactly this attempt in the same locked step as the consume. No second
            // write by conversation id here: it could reach a call that replaced this one. Preview and sending
            // follow that call's own flag on the call screen.
            callState = callState.copy(isCameraOn = true)
        }
    }

    fun hangUpCall() {
        hangUpCall(conversationId)
        sendAction(SharedCallingViewActions.HungUpCall(conversationId))
    }

    fun toggleSpeaker() {
        viewModelScope.launch {
            if (callState.isSpeakerOn) {
                appLogger.i("SharedCallingViewModel: turning off speaker..")
                callState = callState.copy(isSpeakerOn = false)
                turnLoudSpeakerOff()
            } else {
                appLogger.i("SharedCallingViewModel: turning on speaker..")
                callState = callState.copy(isSpeakerOn = true)
                turnLoudSpeakerOn()
            }
        }
    }

    fun flipCamera() {
        viewModelScope.launch {
            if (callState.isOnFrontCamera) {
                appLogger.i("SharedCallingViewModel: flipping to back facing camera..")
                callState = callState.copy(isOnFrontCamera = false)
                flipToBackCamera(conversationId)
            } else {
                appLogger.i("SharedCallingViewModel: flipping to front facing camera..")
                callState = callState.copy(isOnFrontCamera = true)
                flipToFrontCamera(conversationId)
            }
        }
    }

    fun toggleMute(isOnPreviewScreen: Boolean = false) {
        viewModelScope.launch {
            callState.isMuted?.let {
                if (it) {
                    appLogger.i("SharedCallingViewModel: un-muting call..")
                    callState = callState.copy(isMuted = false)
                    unMuteCall(conversationId, !isOnPreviewScreen)
                } else {
                    appLogger.i("SharedCallingViewModel: muting call..")
                    callState = callState.copy(isMuted = true)
                    muteCall(conversationId, !isOnPreviewScreen)
                }
            }
        }
    }

    /**
     * [tappedAttemptId]: the call attempt shown when the user physically tapped, captured before any permission
     * dialog. A choice made for one attempt never applies to a call that replaced it.
     */
    fun toggleVideo(tappedAttemptId: String? = null) {
        when {
            // Switching the camera off is always allowed.
            callState.isCameraOn -> Unit
            callState.isIncomingCall && callState.callStatus in CAMERA_WAITS_FOR_CONNECT -> {
                toggleCameraOnConnect(tappedAttemptId ?: callState.attemptId)
                return
            }
            tappedAttemptId != null && tappedAttemptId != callState.attemptId -> {
                appLogger.i("SharedCallingViewModel: camera tap belonged to a previous call, ignored")
                return
            }
            // Only a connected call, or an own outgoing call while it rings or connects, may start the camera now.
            // Before the first call state is known (CLOSED default) or in any other state, a tap does nothing (R9e).
            !(callState.callStatus == CallStatus.ESTABLISHED ||
                    (!callState.isIncomingCall && callState.callStatus in OWN_PREVIEW_STATUSES)) -> {
                appLogger.i("SharedCallingViewModel: camera tap ignored in ${callState.callStatus}")
                return
            }
        }
        viewModelScope.launch {
            appLogger.i("SharedCallingViewModel: toggling video to ${!callState.isCameraOn}..")
            callState = callState.copy(
                isCameraOn = !callState.isCameraOn
            )
            if (callState.isCameraOn) {
                updateVideoState(conversationId, VideoState.STARTED)
            } else {
                updateVideoState(conversationId, VideoState.STOPPED)
            }
        }
    }

    /** An incoming call that rings or connects: the camera button only records or withdraws the choice (R9e). */
    private fun toggleCameraOnConnect(attemptId: String) {
        viewModelScope.launch {
            if (attemptId != callState.attemptId) return@launch // the tapped call was replaced meanwhile
            if (callState.cameraOnConnect) {
                callState = callState.copy(cameraOnConnect = false)
                cancelCameraOnConnect(conversationId)
            } else {
                callState = callState.copy(cameraOnConnect = requestCameraOnConnect(conversationId, attemptId))
            }
        }
    }

    fun clearVideoPreview() {
        viewModelScope.launch {
            appLogger.i("SharedCallingViewModel: clearing video preview..")
            setVideoPreview(conversationId, PlatformView(null))
        }
    }

    fun setVideoPreview(view: View?) {
        viewModelScope.launch(dispatchers.default()) {
            appLogger.i("SharedCallingViewModel: setting video preview..")
            setVideoPreview(conversationId, PlatformView(null))
            setVideoPreview(conversationId, PlatformView(view))
        }
    }

    fun setUIRotation(@RotationValue rotation: Int) {
        appLogger.i("SharedCallingViewModel: setting UI rotation to $rotation..")
        viewModelScope.launch {
            setUIRotationUseCase(PlatformRotation(rotation))
        }
    }
}

sealed interface SharedCallingViewActions {
    data class HungUpCall(val conversationId: ConversationId) : SharedCallingViewActions
}

private val CAMERA_WAITS_FOR_CONNECT = setOf(CallStatus.INCOMING, CallStatus.ANSWERED)
private val OWN_PREVIEW_STATUSES = setOf(CallStatus.STARTED, CallStatus.ANSWERED)
