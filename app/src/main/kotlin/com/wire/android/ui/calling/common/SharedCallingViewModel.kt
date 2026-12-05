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
import com.wire.kalium.logic.data.call.CallStatus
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
    private val dispatchers: DispatcherProvider
) : ActionsViewModel<SharedCallingViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): SharedCallingViewModel
    }

    var callState by mutableStateOf(CallState(conversationId))

    /** One apply per call instance. A later emission must not send STARTED again. */
    private var appliedCameraRequest = false
    private var callViewResumed = false
    private var callViewKeyguardLocked = false
    /** Hangup suppresses the wish until this call ends, so a stale emission cannot start the camera. */
    private var blockWishUntilCallEnds = false
    private var callGeneration = 0
    private var wishGeneration: Int? = null
    private var cameraWishActive = false
    /** The instance [cameraWishActive] belongs to. A replacement call does not inherit it. */
    private var wishInstanceId: String = ""
    private var latestCall: Call? = null
    /** A stored wish is not adopted after this instance ended or was replaced. */
    private var rejectStoredWish = false
    private var callInstanceOpen = false
    /** Empty until the first call. An empty id is one stable instance, matching calls that have none. */
    private var openInstanceId: String = ""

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
                            conversationTypeKnown = true,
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
                            conversationTypeKnown = true,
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
        // Null is a real emission: the call left this conversation. Dropping it would keep the wish.
        sharedFlow.collectLatest { call ->
            if (call == null) {
                onCallMissing()
                return@collectLatest
            }
            if (isReplacement(call)) {
                onCallReplaced(call)
                return@collectLatest
            }
            latestCall = call
            if (call.status.callInstanceEnded()) {
                publishCall(call, showWish = false)
                if (callInstanceOpen || call.cameraRequested || cameraWishActive) {
                    onCallInstanceEnded(call.cameraRequested || cameraWishActive, call.callInstanceId)
                }
                return@collectLatest
            }
            callInstanceOpen = true
            openInstanceId = call.callInstanceId
            if (blockWishUntilCallEnds) {
                publishCall(call, showWish = false)
                if (call.cameraRequested) clearStoredCameraWish(call.callInstanceId)
                return@collectLatest
            }
            if (rejectStoredWish && call.cameraRequested && !cameraWishActive) {
                clearStoredCameraWish(call.callInstanceId)
            } else if (!rejectStoredWish && call.cameraRequested && wishGeneration != callGeneration) {
                cameraWishActive = true
                wishGeneration = callGeneration
                wishInstanceId = call.callInstanceId
            } else if (cameraWishActive && wishInstanceId.isEmpty() && call.callInstanceId.isNotEmpty()) {
                wishInstanceId = call.callInstanceId
            }
            publishCall(call, showWish = cameraWishActive)
            tryApplyCameraRequest(call)
        }
    }

    /** A second live call in this conversation. Empty ids stay one instance, so older tests keep their call. */
    private fun isReplacement(call: Call): Boolean {
        if (!callInstanceOpen) return false
        val next = call.callInstanceId
        return openInstanceId.isNotEmpty() && next.isNotEmpty() && openInstanceId != next
    }

    private fun publishCall(call: Call, showWish: Boolean) {
        callState = callState.copy(
            callStatus = call.status,
            callerName = call.callerName,
            isMuted = call.isMuted,
            isCameraOn = call.isCameraOn,
            isCbrEnabled = call.isCbrEnabled && call.conversationType == Conversation.Type.OneOnOne,
            isIncoming = call.isIncoming,
            isIncomingVideo = call.isIncomingVideo,
            cameraRequested = showWish && !blockWishUntilCallEnds,
            callInstanceId = call.callInstanceId,
            conversationTypeForCall = call.conversationType.novaHaloKnownCallType(),
            conversationTypeKnown = true,
        )
    }

    private fun onCallMissing() {
        if (!callInstanceOpen && !cameraWishActive && !callState.cameraRequested && latestCall == null) return
        val clear = cameraWishActive || callState.cameraRequested || latestCall?.cameraRequested == true
        val instanceId = latestCall?.callInstanceId ?: openInstanceId
        latestCall = null
        onCallInstanceEnded(clear, instanceId)
    }

    /**
     * The ongoing screen reports this. Minimizing leaves the view below resumed.
     * Locking keeps the keyguard up even when the incoming view stays resumed over it.
     */
    fun onCallViewForeground(resumed: Boolean, keyguardLocked: Boolean) {
        callViewResumed = resumed
        callViewKeyguardLocked = keyguardLocked
        latestCall?.let { tryApplyCameraRequest(it) }
    }

    /**
     * Incoming capture waits for ESTABLISHED, the same call, and a resumed unlocked view.
     * The launch is on viewModelScope: collectLatest would cancel a child when the next call arrives.
     */
    private fun tryApplyCameraRequest(call: Call) {
        if (appliedCameraRequest || blockWishUntilCallEnds) return
        if (!novaHaloMayApplyIncomingCamera(
                sameCall = wishMatches(call),
                resumed = callViewResumed,
                keyguardLocked = callViewKeyguardLocked,
                isIncoming = call.isIncoming,
                status = call.status,
                cameraRequested = cameraWishActive,
                cameraOn = call.isCameraOn,
            )
        ) {
            return
        }
        appliedCameraRequest = true
        val generation = callGeneration
        val instanceId = call.callInstanceId
        viewModelScope.launch {
            val current = latestCall
            if (current == null || !cameraStartStillAllowed(generation, instanceId, current)) {
                appliedCameraRequest = false
                return@launch
            }
            updateVideoState(conversationId, VideoState.STARTED)
            val after = latestCall
            if (after == null || !cameraStartStillAllowed(generation, instanceId, after)) {
                updateVideoState(conversationId, VideoState.STOPPED)
                appliedCameraRequest = false
                return@launch
            }
            updateVideoState.rememberCameraRequest(conversationId, false, instanceId)
            cameraWishActive = false
            callState = callState.copy(cameraRequested = false)
        }
    }

    private fun wishMatches(call: Call): Boolean =
        cameraWishActive && wishGeneration == callGeneration && wishInstanceId == call.callInstanceId

    /** Read again immediately before the camera operation. The call must still be this instance and connected. */
    private fun cameraStartStillAllowed(generation: Int, instanceId: String, call: Call): Boolean =
        generation == callGeneration &&
            wishMatches(call) &&
            call.callInstanceId == instanceId &&
            call.isIncoming &&
            call.status == CallStatus.ESTABLISHED &&
            !call.isCameraOn &&
            !blockWishUntilCallEnds &&
            callViewResumed &&
            !callViewKeyguardLocked

    private fun onCallInstanceEnded(cameraStillRequested: Boolean, instanceId: String) {
        val clear = cameraStillRequested || cameraWishActive || callState.cameraRequested
        cameraWishActive = false
        wishGeneration = null
        wishInstanceId = ""
        appliedCameraRequest = false
        blockWishUntilCallEnds = false
        rejectStoredWish = true
        callInstanceOpen = false
        openInstanceId = ""
        callGeneration += 1
        if (callState.cameraRequested) {
            callState = callState.copy(cameraRequested = false)
        }
        if (clear) clearStoredCameraWish(instanceId)
    }

    /**
     * The next call in this conversation replaced the open one without a gap.
     * The previous wish is dropped and the new call's stored flag is not adopted.
     */
    private fun onCallReplaced(call: Call) {
        val previousId = openInstanceId
        val clearPrevious = cameraWishActive || callState.cameraRequested
        callGeneration += 1
        cameraWishActive = false
        wishGeneration = callGeneration
        wishInstanceId = ""
        appliedCameraRequest = false
        blockWishUntilCallEnds = false
        rejectStoredWish = true
        callInstanceOpen = !call.status.callInstanceEnded()
        openInstanceId = call.callInstanceId
        latestCall = call
        publishCall(call, showWish = false)
        if (clearPrevious) clearStoredCameraWish(previousId)
        if (call.cameraRequested || clearPrevious) clearStoredCameraWish(call.callInstanceId)
    }

    /**
     * Drops a wish that belonged to an attempt that was cancelled, declined, or replaced.
     * The call itself stays. A later accept does not inherit the wish.
     */
    fun discardUnconfirmedCameraWish() {
        val clear = cameraWishActive || callState.cameraRequested || latestCall?.cameraRequested == true
        cameraWishActive = false
        wishGeneration = callGeneration
        wishInstanceId = ""
        rejectStoredWish = true
        appliedCameraRequest = false
        if (callState.cameraRequested) {
            callState = callState.copy(cameraRequested = false)
        }
        if (clear) clearStoredCameraWish(currentInstanceId())
    }

    private fun clearStoredCameraWish(instanceId: String) {
        viewModelScope.launch {
            updateVideoState.rememberCameraRequest(conversationId, false, instanceId)
        }
    }

    private fun currentInstanceId(): String = latestCall?.callInstanceId ?: callState.callInstanceId

    private fun discardCameraWish() {
        val requested = cameraWishActive || callState.cameraRequested || latestCall?.cameraRequested == true
        val instanceId = currentInstanceId()
        cameraWishActive = false
        wishGeneration = null
        wishInstanceId = ""
        appliedCameraRequest = false
        blockWishUntilCallEnds = true
        rejectStoredWish = true
        if (callState.cameraRequested) {
            callState = callState.copy(cameraRequested = false)
        }
        if (requested) clearStoredCameraWish(instanceId)
    }

    /** The incoming screen is this call. Set before the first call emission so a tap cannot start the camera. */
    fun noteIncomingCall() {
        if (!callState.isIncoming) {
            callState = callState.copy(isIncoming = true)
        }
    }

    /** Writes the wish and returns. The caller accepts only after this write. */
    suspend fun rememberIncomingCamera(requested: Boolean) {
        if (blockWishUntilCallEnds && requested) {
            callGeneration += 1
            blockWishUntilCallEnds = false
            appliedCameraRequest = false
        }
        if (requested) rejectStoredWish = false
        cameraWishActive = requested
        wishGeneration = callGeneration
        wishInstanceId = currentInstanceId()
        if (!requested) appliedCameraRequest = false
        callState = callState.copy(cameraRequested = requested, isIncoming = true)
        val generation = callGeneration
        val instanceId = wishInstanceId
        updateVideoState.rememberCameraRequest(conversationId, requested, instanceId)
        if (generation != callGeneration) {
            if (requested) updateVideoState.rememberCameraRequest(conversationId, false, instanceId)
            return
        }
        if (requested) latestCall?.let { tryApplyCameraRequest(it) }
    }

    fun hangUpCall() {
        discardCameraWish()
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

    fun toggleVideo() {
        viewModelScope.launch {
            if (novaHaloDeferIncomingCamera(callState.isIncoming, callState.callStatus)) {
                val requested = !callState.cameraRequested
                appLogger.i("SharedCallingViewModel: remembering camera request $requested until the call connects")
                if (blockWishUntilCallEnds && requested) {
                    callGeneration += 1
                    blockWishUntilCallEnds = false
                    appliedCameraRequest = false
                }
                if (requested) rejectStoredWish = false
                cameraWishActive = requested
                wishGeneration = callGeneration
                wishInstanceId = currentInstanceId()
                if (!requested) appliedCameraRequest = false
                callState = callState.copy(cameraRequested = requested)
                val generation = callGeneration
                val instanceId = wishInstanceId
                updateVideoState.rememberCameraRequest(conversationId, requested, instanceId)
                if (generation != callGeneration && requested) {
                    updateVideoState.rememberCameraRequest(conversationId, false, instanceId)
                    return@launch
                }
                if (requested) latestCall?.let { tryApplyCameraRequest(it) }
                return@launch
            }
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

private fun CallStatus.callInstanceEnded(): Boolean = this == CallStatus.CLOSED ||
    this == CallStatus.CLOSED_INTERNALLY ||
    this == CallStatus.REJECTED ||
    this == CallStatus.MISSED
