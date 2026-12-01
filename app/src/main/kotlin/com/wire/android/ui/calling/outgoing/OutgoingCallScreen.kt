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

import com.wire.android.ui.calling.common.NovaHaloBackdrop
import com.wire.android.ui.calling.common.NovaHaloControlCard
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.NovaHaloVideoHeader
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloEndButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.novaHaloSpeakerButton
import com.wire.android.ui.calling.common.rememberNovaHaloCameraToggle
import androidx.compose.ui.res.stringResource
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.CallAudioBackdrop
import com.wire.android.ui.calling.common.CallAudioIdentity
import com.wire.android.ui.calling.common.CallVideoPreview
import com.wire.android.ui.calling.common.CallerDetails
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.ringingSubtitle
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.outgoingCallViewModel
import com.wire.android.ui.calling.sharedCallingViewModel
import com.wire.android.ui.calling.controlbuttons.CallOptionsControls
import com.wire.android.ui.calling.controlbuttons.HangUpButton
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.MembershipQualifierLabel
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
import com.wire.android.ui.common.bottomsheet.WireBottomSheetDefaults
import com.wire.android.ui.common.bottomsheet.WireBottomSheetScaffold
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
    startWithVideo: Boolean = false,
    sharedCallingViewModel: SharedCallingViewModel = sharedCallingViewModel(conversationId),
    outgoingCallViewModel: OutgoingCallViewModel = outgoingCallViewModel(conversationId, startWithVideo),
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
    // Nova E2E Variante D (Joe, 01.12.): Mikrofon · Lautsprecher · Kamera · Auflegen in der Glas-Karte.
    val cameraToggle = rememberNovaHaloCameraToggle(callState.isCameraOn, toggleVideo, onCameraPermissionPermanentlyDenied)
    val buttons = listOf(
        novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = false),
        novaHaloSpeakerButton(isSpeakerOn = callState.isSpeakerOn, onClick = toggleSpeaker),
        novaHaloCameraButton(isCameraOn = callState.isCameraOn, onClick = cameraToggle),
        novaHaloEndButton(onClick = onHangUpCall),
    )
    val name = callDisplayName(callState.conversationName)
    val status = stringResource(R.string.calling_halo_ringing)

    if (!callState.isCameraOn) {
        NovaHaloStage(
            name = name,
            status = status,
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
            belowTitle = {
                if (callState.membership.hasLabel()) {
                    VerticalSpace.x8()
                    MembershipQualifierLabel(callState.membership)
                }
                SecurityClassificationBannerForConversation(
                    conversationId = callState.conversationId,
                    modifier = Modifier.padding(top = dimensions().spacing8x)
                )
            },
        )
    } else {
        // Ausgehender Videoanruf: eigenes Kamerabild (selbst gewählt) im Vollbild, Name oben, Karte unten.
        Box(modifier = Modifier.fillMaxSize()) {
            NovaHaloBackdrop()
            CallVideoPreview(
                isCameraOn = callState.isCameraOn,
                onVideoPreviewCreated = onVideoPreviewCreated,
                onSelfClearVideoPreview = onSelfClearVideoPreview
            )
            NovaHaloVideoHeader(
                name = name,
                status = status,
                modifier = Modifier.align(Alignment.TopStart),
            )
            NovaHaloMinimiseButton(onMinimiseScreen)
            NovaHaloControlCard(
                buttons = buttons,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            )
        }
    }
}

@Preview
@Composable
fun PreviewOutgoingCallScreen() = WireTheme {
    OutgoingCallContent(CallState(ConversationId("value", "domain")), {}, {}, {}, {}, {}, {}, {}, {})
}
