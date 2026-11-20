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

package com.wire.android.ui.calling.incoming

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.appLogger
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.CallAudioBackdrop
import com.wire.android.ui.calling.common.CallAudioIdentity
import com.wire.android.ui.calling.common.CallVideoPreview
import com.wire.android.ui.calling.common.CallerDetails
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.ringingSubtitle
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.incomingCallViewModel
import com.wire.android.ui.calling.sharedCallingViewModel
import com.wire.android.ui.calling.controlbuttons.AcceptButton
import com.wire.android.ui.calling.controlbuttons.CallOptionsControls
import com.wire.android.ui.calling.controlbuttons.HangUpButton
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.HandleActions
import com.wire.android.ui.common.MembershipQualifierLabel
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
import com.wire.android.ui.common.bottomsheet.WireBottomSheetDefaults
import com.wire.android.ui.common.bottomsheet.WireBottomSheetScaffold
import com.wire.android.ui.common.colorsScheme
import com.wire.android.ui.common.WireDialog
import com.wire.android.ui.common.WireDialogButtonProperties
import com.wire.android.ui.common.WireDialogButtonType
import com.wire.android.ui.common.dialogs.PermissionPermanentlyDeniedDialog
import com.wire.android.ui.common.dialogs.calling.JoinAnywayDialog
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.common.visbility.rememberVisibilityState
import com.wire.android.ui.home.conversations.PermissionPermanentlyDeniedDialogState
import com.wire.android.ui.home.microphonePromptStore
import com.wire.android.ui.home.conversationslist.model.hasLabel
import com.wire.android.ui.common.spacers.VerticalSpace
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireTypography
import com.wire.android.util.permission.LockScreenAcceptDecision
import com.wire.android.util.permission.MicrophonePermissionPolicy
import com.wire.android.util.permission.rememberRecordAudioPermissionFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.wire.android.model.ImageAsset
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID

@Suppress("ParameterWrapping")
@Composable
fun IncomingCallScreen(
    conversationId: ConversationId,
    shouldTryToAnswerCallAutomatically: Boolean,
    incomingCallViewModel: IncomingCallViewModel = incomingCallViewModel(conversationId),
    sharedCallingViewModel: SharedCallingViewModel = sharedCallingViewModel(conversationId),
    onCallAccepted: () -> Unit
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var showMicExplanation by remember { mutableStateOf(false) }
    var micExplanationNeedsUnlock by remember { mutableStateOf(false) }
    var microphonePermanentlyDenied by remember { mutableStateOf(false) }
    var microphonePromptLoaded by remember { mutableStateOf(false) }

    val permissionPermanentlyDeniedDialogState =
        rememberVisibilityState<PermissionPermanentlyDeniedDialogState>()

    fun showPermanentMicDenial() {
        scope.launch {
            context.microphonePromptStore()?.let { store ->
                store.setMicrophonePromptPermanentlyDenied(true)
                store.setMicrophonePromptCompleted(true)
            }
        }
        microphonePermanentlyDenied = true
        permissionPermanentlyDeniedDialogState.show(
            PermissionPermanentlyDeniedDialogState.Visible(
                title = commonR.string.app_permission_dialog_title,
                description = R.string.call_permission_dialog_description
            )
        )
    }

    val audioPermissionCheck = AudioPermissionCheckFlow(
        onAcceptCall = incomingCallViewModel::acceptCall,
        onPermissionDenied = {
            micExplanationNeedsUnlock = context.keyguardLocked()
            showMicExplanation = true
        },
        onPermanentPermissionDecline = ::showPermanentMicDenial
    )

    fun beginAccept() {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        when (
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = context.keyguardLocked(),
                hasPermission = hasPermission,
                permanentlyDenied = microphonePermanentlyDenied,
            )
        ) {
            LockScreenAcceptDecision.Continue -> audioPermissionCheck.launch()
            LockScreenAcceptDecision.UnlockThenAsk -> {
                micExplanationNeedsUnlock = true
                showMicExplanation = true
            }
            LockScreenAcceptDecision.ShowPermanentDenial -> showPermanentMicDenial()
        }
    }

    fun confirmMicExplanation() {
        val needsUnlock = micExplanationNeedsUnlock
        showMicExplanation = false
        val keyguard = activity.getSystemService(KeyguardManager::class.java)
        if (needsUnlock && keyguard != null && keyguard.isKeyguardLocked &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        ) {
            keyguard.requestDismissKeyguard(
                activity,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        activity.runOnUiThread { audioPermissionCheck.launch() }
                    }

                    override fun onDismissCancelled() {
                        activity.runOnUiThread {
                            micExplanationNeedsUnlock = true
                            showMicExplanation = true
                        }
                    }

                    override fun onDismissError() {
                        activity.runOnUiThread { audioPermissionCheck.launch() }
                    }
                }
            )
        } else {
            audioPermissionCheck.launch()
        }
    }

    with(incomingCallViewModel) {
        if (incomingCallState.shouldShowJoinCallAnywayDialog) {
            JoinAnywayDialog(
                onDismiss = ::dismissJoinCallAnywayDialog,
                onConfirm = ::acceptCallAnyway,
            )
        }
    }
    LaunchedEffect(incomingCallViewModel.incomingCallState.flowState) {
        when (incomingCallViewModel.incomingCallState.flowState) {
            is IncomingCallState.FlowState.CallClosed -> {
                activity.finishAndRemoveTask()
            }

            is IncomingCallState.FlowState.CallAccepted -> {
                onCallAccepted()
            }

            is IncomingCallState.FlowState.Default -> {
                /* do nothing */
            }
        }
    }
    LaunchedEffect(Unit) {
        microphonePermanentlyDenied = context.microphonePromptStore()
            ?.isMicrophonePromptPermanentlyDenied()
            ?.first() == true
        microphonePromptLoaded = true
    }
    LaunchedEffect(shouldTryToAnswerCallAutomatically, microphonePromptLoaded) {
        if (shouldTryToAnswerCallAutomatically && microphonePromptLoaded) {
            appLogger.d("IncomingCall - Trying to automatically accept the call")
            beginAccept()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) incomingCallViewModel.bringBackNotificationIfNeeded()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            incomingCallViewModel.bringBackNotificationIfNeeded()
        }
    }
    HandleActions(incomingCallViewModel.actions) { action ->
        when (action) {
            is IncomingCallViewActions.RejectedCall -> activity.finishAndRemoveTask()
        }
    }

    with(sharedCallingViewModel) {
        IncomingCallContent(
            callState = callState,
            toggleMute = { sharedCallingViewModel.toggleMute(true) },
            toggleVideo = ::toggleVideo,
            declineCall = incomingCallViewModel::declineCall,
            acceptCall = ::beginAccept,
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

    if (showMicExplanation) {
        WireDialog(
            title = stringResource(R.string.microphone_permission_prompt_title),
            text = stringResource(R.string.microphone_permission_prompt_message),
            onDismiss = { showMicExplanation = false },
            optionButton1Properties = WireDialogButtonProperties(
                text = stringResource(
                    if (micExplanationNeedsUnlock) {
                        R.string.microphone_permission_unlock_button
                    } else {
                        R.string.microphone_permission_prompt_allow
                    }
                ),
                onClick = ::confirmMicExplanation,
                type = WireDialogButtonType.Primary,
            ),
            dismissButtonProperties = WireDialogButtonProperties(
                text = stringResource(R.string.microphone_permission_prompt_not_now),
                onClick = { showMicExplanation = false },
            ),
        )
    }
}

private fun android.content.Context.keyguardLocked(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IncomingCallContent(
    callState: CallState,
    toggleMute: () -> Unit,
    toggleVideo: () -> Unit,
    declineCall: () -> Unit,
    acceptCall: () -> Unit,
    onVideoPreviewCreated: (view: View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit,
    previewShowsAvatarPicture: Boolean = false,
) {
    BackHandler {
        // DO NOTHING
    }
    val scaffoldState = rememberBottomSheetScaffoldState()
    val audioOnly = !callState.isCameraOn
    val groupCallerName = if (callState.conversationTypeForCall == ConversationTypeForCall.Conference) {
        callState.callerName
    } else {
        null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (audioOnly) {
            CallAudioBackdrop(
                avatarAsset = callState.avatarAssetId,
                showPictureInPreview = previewShowsAvatarPicture,
            )
        }
        WireBottomSheetScaffold(
            sheetDragHandle = null,
            sheetSwipeEnabled = false,
            scaffoldState = scaffoldState,
            sheetPeekHeight = dimensions().defaultIncomingCallSheetPeekHeight,
            sheetContainerColor = if (audioOnly) Color.Transparent else WireBottomSheetDefaults.WireSheetContainerColor,
            sheetShadowElevation = if (audioOnly) 0.dp else BottomSheetDefaults.Elevation,
            containerColor = if (audioOnly) Color.Transparent else WireBottomSheetDefaults.WireContainerColor,
            sheetContent = {
                CallOptionsControls(
                    isMuted = callState.isMuted ?: true,
                    isCameraOn = callState.isCameraOn,
                    isSpeakerOn = callState.isSpeakerOn,
                    toggleSpeaker = {},
                    toggleMute = toggleMute,
                    toggleVideo = toggleVideo,
                    shouldShowSpeakerButton = false,
                    onCameraPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = dimensions().spacing40x,
                            top = dimensions().spacing32x,
                            end = dimensions().spacing40x
                        )
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.align(alignment = Alignment.CenterStart)
                    ) {
                        HangUpButton(
                            size = dimensions().bigCallingControlsSize,
                            iconSize = dimensions().bigCallingHangUpButtonIconSize,
                            onHangUpButtonClicked = { declineCall() }
                        )
                        Text(
                            text = stringResource(id = R.string.calling_button_label_decline),
                            color = colorsScheme().onSurface,
                            style = MaterialTheme.wireTypography.body03,
                            modifier = Modifier.padding(
                                top = dimensions().spacing8x,
                                bottom = dimensions().spacing40x
                            )
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .align(alignment = Alignment.CenterEnd)
                    ) {
                        AcceptButton(
                            size = dimensions().bigCallingControlsSize,
                            iconSize = dimensions().bigCallingAcceptButtonIconSize,
                            buttonClicked = acceptCall
                        )
                        Text(
                            text = stringResource(id = R.string.calling_button_label_accept),
                            color = colorsScheme().onSurface,
                            style = MaterialTheme.wireTypography.body03,
                            modifier = Modifier.padding(
                                top = dimensions().spacing8x,
                                bottom = dimensions().spacing40x
                            )
                        )
                    }
                }
            },
        ) { padding ->
            Box(modifier = if (audioOnly) Modifier.padding(padding) else Modifier) {
                if (audioOnly) {
                    CallAudioIdentity(
                        name = callDisplayName(callState.conversationName),
                        subtitle = ringingSubtitle(groupCallerName, callState.conversationTypeForCall),
                        avatarAsset = callState.avatarAssetId,
                        accentId = callState.accentId,
                        pulsing = true,
                        isCbrEnabled = callState.isCbrEnabled,
                        showPictureInPreview = previewShowsAvatarPicture,
                        onMinimise = onMinimiseScreen,
                        nameTrailing = {
                            ConversationVerificationIcons(
                                callState.protocolInfo,
                                callState.mlsVerificationStatus,
                                callState.proteusVerificationStatus,
                            )
                        },
                        belowName = {
                            if (callState.membership.hasLabel()) {
                                VerticalSpace.x16()
                                MembershipQualifierLabel(callState.membership)
                            }
                            SecurityClassificationBannerForConversation(
                                conversationId = callState.conversationId,
                                modifier = Modifier.padding(top = dimensions().spacing8x)
                            )
                        },
                    )
                } else {
                    CallVideoPreview(
                        isCameraOn = callState.isCameraOn,
                        onVideoPreviewCreated = onVideoPreviewCreated,
                        onSelfClearVideoPreview = onSelfClearVideoPreview
                    )
                    CallerDetails(
                        conversationId = callState.conversationId,
                        conversationName = callState.conversationName,
                        isCameraOn = callState.isCameraOn,
                        isCbrEnabled = callState.isCbrEnabled,
                        avatarAssetId = callState.avatarAssetId,
                        conversationTypeForCall = callState.conversationTypeForCall,
                        membership = callState.membership,
                        groupCallerName = groupCallerName,
                        protocolInfo = callState.protocolInfo,
                        mlsVerificationStatus = callState.mlsVerificationStatus,
                        proteusVerificationStatus = callState.proteusVerificationStatus,
                        onMinimiseScreen = onMinimiseScreen,
                        accentId = callState.accentId
                    )
                }
            }
        }
    }
}

@Composable
fun AudioPermissionCheckFlow(
    onAcceptCall: () -> Unit,
    onPermanentPermissionDecline: () -> Unit,
    onPermissionDenied: () -> Unit = {},
) = rememberRecordAudioPermissionFlow(
    onPermissionGranted = {
        appLogger.d("IncomingCall - Audio permission granted")
        onAcceptCall()
    },
    onPermissionDenied = onPermissionDenied,
    onPermissionPermanentlyDenied = onPermanentPermissionDecline
)

@Preview(name = "Incoming initials", widthDp = 390, heightDp = 844)
@Composable
fun PreviewIncomingOneOnOneCallScreen() = WireTheme {
    IncomingCallContent(
        callState = CallState(
            conversationId = ConversationId("value", "domain"),
            conversationName = ConversationName.Known("Jon Doe"),
            conversationTypeForCall = ConversationTypeForCall.OneOnOne
        ),
        toggleMute = { },
        toggleVideo = { },
        declineCall = { },
        acceptCall = { },
        onVideoPreviewCreated = { },
        onSelfClearVideoPreview = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { }
    )
}

@Preview(name = "Incoming with picture", widthDp = 390, heightDp = 844)
@Composable
fun PreviewIncomingCallWithPicture() = WireTheme {
    IncomingCallContent(
        callState = CallState(
            conversationId = ConversationId("value", "domain"),
            conversationName = ConversationName.Known("Jon Doe"),
            conversationTypeForCall = ConversationTypeForCall.OneOnOne,
            avatarAssetId = ImageAsset.UserAvatarAsset(QualifiedID("preview", "domain")),
        ),
        toggleMute = { },
        toggleVideo = { },
        declineCall = { },
        acceptCall = { },
        onVideoPreviewCreated = { },
        onSelfClearVideoPreview = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { },
        previewShowsAvatarPicture = true,
    )
}

@Preview(name = "Incoming tablet", widthDp = 840, heightDp = 1200)
@Composable
fun PreviewIncomingCallTablet() = WireTheme {
    IncomingCallContent(
        callState = CallState(
            conversationId = ConversationId("value", "domain"),
            conversationName = ConversationName.Known("Jon Doe"),
            conversationTypeForCall = ConversationTypeForCall.OneOnOne,
            avatarAssetId = ImageAsset.UserAvatarAsset(QualifiedID("preview", "domain")),
        ),
        toggleMute = { },
        toggleVideo = { },
        declineCall = { },
        acceptCall = { },
        onVideoPreviewCreated = { },
        onSelfClearVideoPreview = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { },
        previewShowsAvatarPicture = true,
    )
}

@Preview
@Composable
fun PreviewIncomingGroupCallScreen() = WireTheme {
    IncomingCallContent(
        callState = CallState(
            conversationId = ConversationId("value", "domain"),
            conversationName = ConversationName.Known("Fake group name"),
            callerName = "Jon Doe",
            conversationTypeForCall = ConversationTypeForCall.Conference
        ),
        toggleMute = { },
        toggleVideo = { },
        declineCall = { },
        acceptCall = { },
        onVideoPreviewCreated = { },
        onSelfClearVideoPreview = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { }
    )
}
