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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.CallVideoPreview
import com.wire.android.ui.calling.common.CallerDetails
import com.wire.android.ui.calling.common.NovaHalo
import com.wire.android.ui.calling.common.NovaHaloControlCard
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloEndButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.novaHaloSpeakerButton
import com.wire.android.ui.calling.common.rememberCallingCameraClick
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
    sharedCallingViewModel: SharedCallingViewModel = sharedCallingViewModel(conversationId),
    outgoingCallViewModel: OutgoingCallViewModel = outgoingCallViewModel(conversationId),
    onCallAccepted: () -> Unit
) {
    val permissionPermanentlyDeniedDialogState =
        rememberVisibilityState<PermissionPermanentlyDeniedDialogState>()

    val activity = LocalActivity.current

    LaunchedEffect(outgoingCallViewModel.state.flowState) {
        when (outgoingCallViewModel.state.flowState) {
            OutgoingCallState.FlowState.CallClosed -> {
                activity.finishAndRemoveTask()
            }

            OutgoingCallState.FlowState.CallEstablished -> {
                onCallAccepted()
            }

            OutgoingCallState.FlowState.Default -> {
                /* do nothing */
            }
        }
    }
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

    PermissionPermanentlyDeniedDialog(
        dialogState = permissionPermanentlyDeniedDialogState,
        hideDialog = permissionPermanentlyDeniedDialogState::dismiss
    )
}

@Composable
private fun OutgoingCallContent(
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
    val audioOnly = !callState.isCameraOn
    // Same four actions as before: microphone, speaker, camera, hang up.
    val cameraClick = rememberCallingCameraClick(
        onCameraButtonClicked = toggleVideo,
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val buttons = listOf(
        novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = false),
        novaHaloSpeakerButton(isSpeakerOn = callState.isSpeakerOn, onClick = toggleSpeaker),
        novaHaloCameraButton(isCameraOn = callState.isCameraOn, onClick = cameraClick),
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

    if (audioOnly) {
        NovaHaloStage(
            name = callDisplayName(callState.conversationName),
            status = stringResource(R.string.calling_halo_ringing),
            avatarAsset = callState.avatarAssetId,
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
        )
    } else {
        Box(modifier = Modifier.fillMaxSize()) {
            CallVideoPreview(
                isCameraOn = callState.isCameraOn,
                onVideoPreviewCreated = onVideoPreviewCreated,
                onSelfClearVideoPreview = onSelfClearVideoPreview
            )
            CallerDetails(
                callState.conversationId,
                conversationName = callState.conversationName,
                isCameraOn = callState.isCameraOn,
                isCbrEnabled = callState.isCbrEnabled,
                avatarAssetId = callState.avatarAssetId,
                conversationTypeForCall = callState.conversationTypeForCall,
                membership = callState.membership,
                groupCallerName = null,
                protocolInfo = callState.protocolInfo,
                mlsVerificationStatus = callState.mlsVerificationStatus,
                proteusVerificationStatus = callState.proteusVerificationStatus,
                onMinimiseScreen = onMinimiseScreen,
                accentId = callState.accentId,
            )
            NovaHaloControlCard(
                buttons = buttons,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = dimensions().spacing16x, end = dimensions().spacing16x, bottom = dimensions().spacing16x)
            )
        }
    }
}

@Preview
@Composable
fun PreviewOutgoingCallScreen() = WireTheme {
    OutgoingCallContent(CallState(ConversationId("value", "domain")), {}, {}, {}, {}, {}, {}, {}, {})
}
