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

import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloEndButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.novaHaloSpeakerButton
import com.wire.android.ui.calling.common.rememberNovaHaloCameraToggle
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.callDisplayName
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
    // Vorlage D-*-out: Halo bleibt, die Kamera ist nur ein Wunsch. Vollbild und STARTED erst nach dem Verbinden.
    // Die Wahl liegt im ViewModel, damit eine neue Activity nicht wieder mit „aus“ startet.
    val cameraRequested = outgoingCallViewModel.state.cameraRequested
    // Überlebt die Activity. Der neue ViewModel-Stand darf den schon verbundenen Anruf nicht verwerfen.
    val attemptStart = rememberSaveable { System.currentTimeMillis() }
    LaunchedEffect(attemptStart) {
        outgoingCallViewModel.bindAttempt(attemptStart)
    }

    LaunchedEffect(outgoingCallViewModel.state.flowState) {
        when (outgoingCallViewModel.state.flowState) {
            OutgoingCallState.FlowState.CallClosed -> {
                activity.finishAndRemoveTask()
            }

            OutgoingCallState.FlowState.CallEstablished -> {
                val choice = outgoingCallViewModel.pendingCameraChoice()
                if (choice == null) {
                    // Schreiben ist schon bestätigt. Diese Activity navigiert trotzdem, die alte nicht noch einmal.
                    onCallAccepted()
                } else {
                    sharedCallingViewModel.writeCameraChoice(choice)
                    if (outgoingCallViewModel.completeCameraHandoff()) onCallAccepted()
                }
            }

            OutgoingCallState.FlowState.Default -> {
                /* do nothing */
            }
        }
    }
    with(sharedCallingViewModel) {
        OutgoingCallContent(
            callState = callState,
            cameraRequested = cameraRequested,
            onCameraRequested = outgoingCallViewModel::onCameraRequested,
            toggleMute = ::toggleMute,
            toggleSpeaker = ::toggleSpeaker,
            onHangUpCall = outgoingCallViewModel::hangUpCall,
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
    cameraRequested: Boolean,
    onCameraRequested: (Boolean) -> Unit,
    toggleMute: () -> Unit,
    toggleSpeaker: () -> Unit,
    onHangUpCall: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit
) {
    BackHandler {
        // DO NOTHING
    }
    // Nova E2E Variante D (Joe, 01.12.): Mikrofon · Lautsprecher · Kamera · Auflegen in der Glas-Karte.
    // Kein eigenes Bild und kein VideoState.STARTED, solange es klingelt (Grok 01.12.).
    val cameraToggle = rememberNovaHaloCameraToggle(
        isCameraOn = cameraRequested,
        toggleVideo = { onCameraRequested(!cameraRequested) },
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val buttons = listOf(
        novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = false),
        novaHaloSpeakerButton(isSpeakerOn = callState.isSpeakerOn, onClick = toggleSpeaker),
        novaHaloCameraButton(isCameraOn = cameraRequested, onClick = cameraToggle),
        novaHaloEndButton(onClick = onHangUpCall),
    )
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
}

@Preview
@Composable
fun PreviewOutgoingCallScreen() = WireTheme {
    OutgoingCallContent(
        callState = CallState(ConversationId("value", "domain")),
        cameraRequested = false,
        onCameraRequested = {},
        toggleMute = {},
        toggleSpeaker = {},
        onHangUpCall = {},
        onCameraPermissionPermanentlyDenied = {},
        onMinimiseScreen = {},
    )
}
