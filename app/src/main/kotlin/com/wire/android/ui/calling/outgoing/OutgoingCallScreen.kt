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

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.CallVideoPreview
import com.wire.android.ui.calling.common.novaHaloPassContactPhoto
import com.wire.android.ui.calling.common.NovaHalo
import com.wire.android.ui.calling.common.NovaCallEndHost
import com.wire.android.ui.calling.common.NovaReportCallContentDrawn
import com.wire.android.ui.calling.common.NovaHaloBackdrop
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.novaHaloComposeOutgoingPreview
import com.wire.android.ui.calling.common.novaHaloMayStartSelfPreview
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloEndButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.novaHaloSpeakerButton
import com.wire.android.ui.calling.common.rememberCallingCameraClick
import com.wire.android.ui.calling.common.ringingSubtitle
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.outgoingCallViewModel
import com.wire.android.ui.calling.sharedCallingViewModel
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.MembershipQualifierLabel
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.common.spacers.VerticalSpace
import com.wire.android.ui.home.conversationslist.model.hasLabel
import com.wire.android.ui.common.dialogs.PermissionPermanentlyDeniedDialog
import com.wire.android.ui.common.visbility.rememberVisibilityState
import com.wire.android.ui.home.conversations.PermissionPermanentlyDeniedDialogState
import com.wire.android.ui.theme.WireTheme
import com.wire.kalium.logic.data.id.ConversationId

@Suppress("ParameterWrapping")
@Composable
fun OutgoingCallScreen(
    conversationId: ConversationId,
    requestId: String? = null,
    sharedCallingViewModel: SharedCallingViewModel = sharedCallingViewModel(conversationId),
    outgoingCallViewModel: OutgoingCallViewModel = outgoingCallViewModel(conversationId, requestId),
    onCallAccepted: () -> Unit
) {
    val permissionPermanentlyDeniedDialogState =
        rememberVisibilityState<PermissionPermanentlyDeniedDialogState>()

    val activity = LocalActivity.current

    LaunchedEffect(outgoingCallViewModel.state.flowState) {
        when (outgoingCallViewModel.state.flowState) {
            OutgoingCallState.FlowState.CallClosed -> {
                // The Nova end screen closes the activity itself (timer or a tap).
                if (outgoingCallViewModel.state.endScreen == null) activity.finishAndRemoveTask()
            }

            OutgoingCallState.FlowState.CallEstablished -> {
                onCallAccepted()
            }

            OutgoingCallState.FlowState.Default -> {
                /* do nothing */
            }
        }
    }
    val endScreen = outgoingCallViewModel.state.endScreen
    if (endScreen != null) {
        NovaCallEndHost(
            state = endScreen,
            conversationId = conversationId,
            callState = sharedCallingViewModel.callState,
            isCurrent = { outgoingCallViewModel.state.endScreen == endScreen },
        )
    } else {
        // The call window flags come back only after this call content has drawn (never from a leaving end screen).
        NovaReportCallContentDrawn()
        with(sharedCallingViewModel) {
            OutgoingCallContent(
                callState = callState,
                toggleMute = ::toggleMute,
                toggleSpeaker = ::toggleSpeaker,
                toggleVideo = ::toggleVideo,
                onHangUpCall = outgoingCallViewModel::hangUpCall,
                onVideoPreviewCreated = ::setVideoPreview,
                onSelfClearVideoPreview = ::clearVideoPreview,
                onCameraPermissionPermanentlyDenied = {
                    permissionPermanentlyDeniedDialogState.show(
                        PermissionPermanentlyDeniedDialogState.Visible(
                            title = commonR.string.app_permission_dialog_title,
                            description = R.string.camera_permission_dialog_description
                        )
                    )
                },
                onMinimiseScreen = {
                    activity.moveTaskToBack(true)
                }
            )
            ObserveRotation(::setUIRotation)
        }
    }

    // Call dialogs belong to the active call; the end screen hides them.
    if (endScreen == null) {
        PermissionPermanentlyDeniedDialog(
            dialogState = permissionPermanentlyDeniedDialogState,
            hideDialog = permissionPermanentlyDeniedDialogState::dismiss
        )
    }
}

@Composable
internal fun OutgoingCallContent(
    callState: CallState,
    toggleMute: () -> Unit,
    toggleSpeaker: () -> Unit,
    toggleVideo: () -> Unit,
    onHangUpCall: () -> Unit,
    onVideoPreviewCreated: (view: View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit
) {
    BackHandler {
        // DO NOTHING
    }
    // Same four actions as before, in the 58761 order: microphone, camera, speaker, hang up.
    val cameraClick = rememberCallingCameraClick(
        onCameraButtonClicked = toggleVideo,
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val buttons = listOf(
        novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = true),
        novaHaloCameraButton(isCameraOn = callState.isCameraOn, onClick = cameraClick),
        novaHaloSpeakerButton(isSpeakerOn = callState.isSpeakerOn, onClick = toggleSpeaker),
        novaHaloEndButton(onClick = onHangUpCall),
    )
    val belowTitle: @Composable () -> Unit = {
        if (callState.isCbrEnabled) {
            Text(
                text = stringResource(id = R.string.calling_constant_bit_rate_indication).uppercase(
                    LocalLocale.current.platformLocale
                ),
                color = NovaHalo.TextSecondary,
                modifier = Modifier.padding(top = dimensions().spacing8x)
            )
        }
        if (callState.membership.hasLabel()) {
            VerticalSpace.x16()
            MembershipQualifierLabel(callState.membership)
        }
        SecurityClassificationBannerForConversation(
            conversationId = callState.conversationId,
            modifier = Modifier.padding(top = dimensions().spacing8x)
        )
    }

    val showCamera = novaHaloMayStartSelfPreview(outgoing = true, cameraOn = callState.isCameraOn)
    NovaHaloStage(
        name = callDisplayName(callState.conversationName),
        status = ringingSubtitle(null, callState.conversationTypeForCall),
        // as at 58761 and on the ringing screen: no contact photo while the camera is on, the initials stay
        avatarAsset = callState.avatarAssetId.takeIf { novaHaloPassContactPhoto(callState.isCameraOn) },
        accentId = callState.accentId,
        phase = NovaHaloPhase.Ringing,
        buttons = buttons,
        topStart = { NovaHaloMinimiseButton(onMinimiseScreen) },
        nameTrailing = {
            ConversationVerificationIcons(
                callState.protocolInfo,
                callState.mlsVerificationStatus,
                callState.proteusVerificationStatus,
            )
        },
        belowTitle = belowTitle,
        // A camera surface cannot be sampled by Compose blur, so the card keeps the veil only.
        blurBackdrop = !showCamera,
        backdrop = {
            OutgoingCallBackdrop(
                showCamera = showCamera,
                onVideoPreviewCreated = onVideoPreviewCreated,
                onSelfClearVideoPreview = onSelfClearVideoPreview,
            )
        },
    )
}

/**
 * Outgoing video uses the same halo as audio. The camera fills the background only while it is on.
 * Snapshots skip the camera view. An audio call does not compose the preview, so it never clears one.
 * Registering and clearing the preview stays inside [CallVideoPreview], as in 9f90d2e17.
 */
@Composable
private fun OutgoingCallBackdrop(
    showCamera: Boolean,
    onVideoPreviewCreated: (View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
) {
    val inspection = LocalInspectionMode.current
    if (novaHaloComposeOutgoingPreview(showCamera) && !inspection) {
        Box(modifier = Modifier.fillMaxSize()) {
            CallVideoPreview(
                isCameraOn = true,
                onVideoPreviewCreated = onVideoPreviewCreated,
                onSelfClearVideoPreview = onSelfClearVideoPreview,
                modifier = Modifier.fillMaxSize(),
            )
            Box(modifier = Modifier.fillMaxSize().background(NovaHalo.CameraVeil))
        }
    } else {
        NovaHaloBackdrop()
        if (showCamera) {
            Box(modifier = Modifier.fillMaxSize().background(NovaHalo.CameraVeil))
        }
    }
}

@Preview
@Composable
fun PreviewOutgoingCallScreen() = WireTheme {
    OutgoingCallContent(CallState(ConversationId("value", "domain")), {}, {}, {}, {}, {}, {}, {}, {})
}
