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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.appLogger
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.CallVideoPreview
import com.wire.android.ui.calling.common.NovaHaloButton
import com.wire.android.ui.calling.common.NovaHaloButtonStyle
import com.wire.android.ui.calling.common.NovaHaloBackdrop
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.NovaHalo
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.novaHaloPassContactPhoto
import com.wire.android.ui.calling.common.novaHaloSelfPreviewFollowsCamera
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.rememberCallingCameraClick
import com.wire.android.ui.calling.common.ringingSubtitle
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.incomingCallViewModel
import com.wire.android.ui.calling.sharedCallingViewModel
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.HandleActions
import com.wire.android.ui.common.MembershipQualifierLabel
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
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
import com.wire.android.util.permission.LockScreenAcceptDecision
import com.wire.android.util.permission.MicrophonePermissionPolicy
import com.wire.android.util.permission.MicrophoneStoredResult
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
    var microphoneStoredResult by remember { mutableStateOf(MicrophoneStoredResult.Undecided) }
    var microphonePromptLoaded by remember { mutableStateOf(false) }

    val permissionPermanentlyDeniedDialogState =
        rememberVisibilityState<PermissionPermanentlyDeniedDialogState>()

    fun showMicSettingsHint() {
        permissionPermanentlyDeniedDialogState.show(
            PermissionPermanentlyDeniedDialogState.Visible(
                title = commonR.string.app_permission_dialog_title,
                description = R.string.call_permission_dialog_description,
                positiveButton = R.string.microphone_permission_open_settings,
            )
        )
    }

    fun persistMicResult(result: MicrophoneStoredResult, permanentlyDenied: Boolean? = null) {
        microphoneStoredResult = result
        if (permanentlyDenied != null) microphonePermanentlyDenied = permanentlyDenied
        scope.launch {
            context.microphonePromptStore()?.let { store ->
                store.setMicrophonePromptResult(result)
                if (permanentlyDenied != null) {
                    store.setMicrophonePromptPermanentlyDenied(permanentlyDenied)
                }
            }
        }
    }

    val audioPermissionCheck = AudioPermissionCheckFlow(
        onAcceptCall = {
            persistMicResult(MicrophoneStoredResult.Granted, permanentlyDenied = false)
            incomingCallViewModel.acceptCall()
        },
        onPermissionDenied = {
            persistMicResult(MicrophoneStoredResult.Denied)
            showMicSettingsHint()
        },
        onPermanentPermissionDecline = {
            persistMicResult(MicrophoneStoredResult.Denied, permanentlyDenied = true)
            showMicSettingsHint()
        }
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
                storedResult = microphoneStoredResult,
            )
        ) {
            LockScreenAcceptDecision.Continue -> audioPermissionCheck.launch()
            LockScreenAcceptDecision.UnlockThenAsk -> {
                micExplanationNeedsUnlock = true
                showMicExplanation = true
            }
            LockScreenAcceptDecision.ShowPermanentDenial -> showMicSettingsHint()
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
        val store = context.microphonePromptStore()
        microphonePermanentlyDenied = store?.isMicrophonePromptPermanentlyDenied()?.first() == true
        microphoneStoredResult = store?.microphonePromptResult()?.first() ?: MicrophoneStoredResult.Undecided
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
            toggleVideo = { tapped -> toggleVideo(tapped) },
            declineCall = incomingCallViewModel::declineCall,
            acceptCall = ::beginAccept,
            acceptAudioOnly = ::beginAccept,
            acceptWithVideo = ::beginAccept,
            onAcceptIntent = incomingCallViewModel::setAcceptMode,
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
            onDismiss = {
                showMicExplanation = false
                persistMicResult(MicrophoneStoredResult.Denied)
            },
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
                onClick = {
                    showMicExplanation = false
                    persistMicResult(MicrophoneStoredResult.Denied)
                },
            ),
        )
    }
}

private fun android.content.Context.keyguardLocked(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

@Composable
internal fun IncomingCallContent(
    callState: CallState,
    toggleMute: () -> Unit,
    toggleVideo: (tappedAttemptId: String) -> Unit,
    declineCall: () -> Unit,
    acceptCall: () -> Unit,
    onVideoPreviewCreated: (view: View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit,
    previewShowsAvatarPicture: Boolean = false,
    acceptWithVideo: () -> Unit = acceptCall,
    acceptAudioOnly: () -> Unit = acceptCall,
    /** Called at the physical tap, before permission dialogs: which accept and for which call attempt. */
    onAcceptIntent: (mode: AcceptMode, attemptId: String) -> Unit = { _, _ -> },
) {
    // The attempt shown at the physical tap; permission dialogs return later and must not pick up a newer call.
    var tappedAttemptId by remember { mutableStateOf("") }
    BackHandler {
        // DO NOTHING
    }
    val groupCallerName = if (callState.conversationTypeForCall == ConversationTypeForCall.Conference) {
        callState.callerName
    } else {
        null
    }
    val cameraPermissionClick = rememberCallingCameraClick(
        onCameraButtonClicked = { toggleVideo(tappedAttemptId) },
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val cameraClick = {
        tappedAttemptId = callState.attemptId
        cameraPermissionClick()
    }
    // "Mit Video" asks for the camera permission now, but the camera itself starts only after connecting (R9e).
    val withVideoClick = rememberCallingCameraClick(
        onCameraButtonClicked = acceptWithVideo,
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val decline = NovaHaloButton(
        icon = R.drawable.ic_call_reject,
        label = stringResource(R.string.calling_halo_decline),
        contentDescription = stringResource(R.string.calling_halo_decline),
        style = NovaHaloButtonStyle.Danger,
        onClick = declineCall,
    )
    // Video call (Design D): "Ablehnen · Nur Audio · Mit Video", no camera before connecting.
    // Audio call: Android provisional (Joe 03.12.): decline, microphone, camera, accept, until a quick reply exists.
    val buttons = if (callState.isVideoCall) listOf(
        decline,
        NovaHaloButton(
            icon = R.drawable.ic_call_accept,
            label = stringResource(R.string.calling_halo_audio_only),
            contentDescription = stringResource(R.string.calling_halo_audio_only),
            style = NovaHaloButtonStyle.Neutral,
            onClick = {
                onAcceptIntent(AcceptMode.AudioOnly, callState.attemptId)
                acceptAudioOnly()
            },
        ),
        NovaHaloButton(
            icon = R.drawable.ic_camera_on,
            label = stringResource(R.string.calling_halo_with_video),
            contentDescription = stringResource(R.string.calling_halo_with_video),
            style = NovaHaloButtonStyle.Accept,
            onClick = {
                onAcceptIntent(AcceptMode.WithVideo, callState.attemptId)
                withVideoClick()
            },
        ),
    ) else listOf(
        decline,
        novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = false),
        // R9e: before connecting the button only shows the choice; the camera itself stays off.
        novaHaloCameraButton(isCameraOn = callState.isCameraOn || callState.cameraOnConnect, onClick = cameraClick),
        NovaHaloButton(
            icon = R.drawable.ic_call_accept,
            label = stringResource(R.string.calling_halo_accept),
            contentDescription = stringResource(R.string.calling_halo_accept),
            style = NovaHaloButtonStyle.Accept,
            onClick = {
                onAcceptIntent(AcceptMode.Default, callState.attemptId)
                acceptCall()
            },
        ),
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

    // 58761 hid the contact photo whenever the camera status was set. The initials circle stays.
    val passContactPhoto = novaHaloPassContactPhoto(callState.isCameraOn)
    // Same as 9f90d2e17: the local preview is on while the camera flag is on, for 1:1 and groups.
    // Design D draws it full-bleed under the 0.35 veil. The connect-time camera lock is a later build.
    val showCamera = novaHaloSelfPreviewFollowsCamera(callState.isCameraOn)
    NovaHaloStage(
        name = callDisplayName(callState.conversationName),
        status = ringingSubtitle(groupCallerName, callState.conversationTypeForCall),
        avatarAsset = callState.avatarAssetId.takeIf { passContactPhoto },
        accentId = callState.accentId,
        phase = NovaHaloPhase.Ringing,
        buttons = buttons,
        showPictureInPreview = previewShowsAvatarPicture && passContactPhoto,
        allowProfilePicture = passContactPhoto,
        topStart = { NovaHaloMinimiseButton(onMinimiseScreen) },
        nameTrailing = {
            ConversationVerificationIcons(
                callState.protocolInfo,
                callState.mlsVerificationStatus,
                callState.proteusVerificationStatus,
            )
        },
        belowTitle = belowTitle,
        blurBackdrop = !showCamera,
        backdrop = {
            IncomingRingingBackdrop(
                showCamera = showCamera,
                onVideoPreviewCreated = onVideoPreviewCreated,
                onSelfClearVideoPreview = onSelfClearVideoPreview,
            )
        },
    )
}

/**
 * Incoming video uses the same halo as audio. The camera fills the background only while it is on.
 * Snapshots skip the camera view and keep the veil. An audio ring does not compose the preview,
 * so it never clears one. Registering the preview stays inside [CallVideoPreview], as in 9f90d2e17.
 */
@Composable
private fun IncomingRingingBackdrop(
    showCamera: Boolean,
    onVideoPreviewCreated: (View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
) {
    val inspection = LocalInspectionMode.current
    if (showCamera && !inspection) {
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
