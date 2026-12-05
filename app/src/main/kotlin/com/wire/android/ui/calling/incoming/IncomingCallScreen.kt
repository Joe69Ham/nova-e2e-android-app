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
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.ui.calling.common.NovaHalo
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.novaHaloCameraShown
import com.wire.android.ui.calling.common.novaHaloIncomingOneToOneVideo
import com.wire.android.ui.calling.common.novaHaloMayStartSelfPreview
import com.wire.android.ui.calling.common.novaHaloPassContactPhoto
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.rememberCallingCameraClick
import com.wire.android.util.extension.getActivity
import com.wire.android.util.permission.rememberCameraPermissionFlow
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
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

    lateinit var launchAudioPermission: () -> Unit
    lateinit var launchCameraPermission: () -> Unit
    // unlockForCameraOnly is declared below continueAcceptAfterKeyguard and calls that step back.
    lateinit var unlockForCameraOnlyAction: () -> Unit

    fun deliverPermission(permission: PendingPermission, granted: Boolean): PermissionDelivery {
        val ticket = incomingCallViewModel.ticket(permission) ?: return PermissionDelivery.Ignored
        return incomingCallViewModel.onPermissionResult(
            callInstanceId = ticket.callInstanceId,
            attemptId = ticket.attemptId,
            permission = permission,
            granted = granted,
        )
    }

    val audioPermissionCheck = AudioPermissionCheckFlow(
        onAcceptCall = {
            when (deliverPermission(PendingPermission.MIC, granted = true)) {
                PermissionDelivery.Accepted ->
                    persistMicResult(MicrophoneStoredResult.Granted, permanentlyDenied = false)
                else -> Unit
            }
        },
        onPermissionDenied = {
            if (deliverPermission(PendingPermission.MIC, granted = false) != PermissionDelivery.MicrophoneDenied) return@AudioPermissionCheckFlow
            persistMicResult(MicrophoneStoredResult.Denied)
            showMicSettingsHint()
        },
        onPermanentPermissionDecline = {
            if (deliverPermission(PendingPermission.MIC, granted = false) != PermissionDelivery.MicrophoneDenied) return@AudioPermissionCheckFlow
            persistMicResult(MicrophoneStoredResult.Denied, permanentlyDenied = true)
            showMicSettingsHint()
        }
    )

    val cameraForVideoAccept = rememberCameraPermissionFlow(
        onPermissionGranted = {
            if (deliverPermission(PendingPermission.CAMERA, granted = true) != PermissionDelivery.ProceedToMicrophone) {
                return@rememberCameraPermissionFlow
            }
            scope.launch {
                sharedCallingViewModel.rememberIncomingCamera(requested = true)
                launchAudioPermission()
            }
        },
        onPermissionDenied = {
            if (deliverPermission(PendingPermission.CAMERA, granted = false) != PermissionDelivery.CameraDeniedAnswerAudio) {
                return@rememberCameraPermissionFlow
            }
            scope.launch {
                sharedCallingViewModel.rememberIncomingCamera(requested = false)
                launchAudioPermission()
            }
        },
        onPermissionPermanentlyDenied = {
            if (deliverPermission(PendingPermission.CAMERA, granted = false) != PermissionDelivery.CameraDeniedAnswerAudio) {
                return@rememberCameraPermissionFlow
            }
            scope.launch {
                sharedCallingViewModel.rememberIncomingCamera(requested = false)
                launchAudioPermission()
            }
        },
    )
    launchAudioPermission = {
        if (incomingCallViewModel.noteLaunch(PendingPermission.MIC) != null) {
            audioPermissionCheck.launch()
        }
    }
    launchCameraPermission = {
        if (incomingCallViewModel.noteLaunch(PendingPermission.CAMERA) != null) {
            cameraForVideoAccept.launch()
        }
    }

    fun continueAcceptAfterKeyguard() {
        val attempt = incomingCallViewModel.acceptAttempt
        if (attempt == null) return
        if (!attempt.awaitingCamera) {
            launchAudioPermission()
            return
        }
        when (
            incomingVideoAcceptStep(
                cameraGranted = context.hasCameraPermission(),
                keyguardLocked = context.keyguardLocked(),
            )
        ) {
            IncomingVideoAcceptStep.AnswerVideo -> {
                scope.launch {
                    sharedCallingViewModel.rememberIncomingCamera(requested = true)
                    incomingCallViewModel.onCameraAlreadyGranted()
                    launchAudioPermission()
                }
            }
            IncomingVideoAcceptStep.UnlockBeforeCameraDialog -> unlockForCameraOnlyAction()
            IncomingVideoAcceptStep.AskCamera -> launchCameraPermission()
        }
    }

    fun unlockForCameraOnly() {
        if (incomingCallViewModel.noteLaunch(PendingPermission.UNLOCK) == null) return
        activity.dismissKeyguardThen(
            onUnlocked = {
                if (deliverPermission(PendingPermission.UNLOCK, granted = true) != PermissionDelivery.Unlocked) return@dismissKeyguardThen
                continueAcceptAfterKeyguard()
            },
            onFailed = {
                // The camera dialog never opened. Do not answer and do not store a microphone denial.
                deliverPermission(PendingPermission.UNLOCK, granted = false)
            },
        )
    }
    unlockForCameraOnlyAction = { unlockForCameraOnly() }

    fun beginStandardAttempt() {
        val type = novaHaloStandardAnswerType(
            isCameraOn = sharedCallingViewModel.callState.isCameraOn,
            cameraRequested = sharedCallingViewModel.callState.cameraRequested,
        )
        incomingCallViewModel.beginAttempt(
            callInstanceId = sharedCallingViewModel.callState.callInstanceId,
            media = if (type == AnswerCallType.VIDEO) AcceptMedia.VIDEO else AcceptMedia.AUDIO,
            explicit = type != null,
        )
    }

    fun beginAccept() {
        if (incomingCallViewModel.acceptAttempt == null) beginStandardAttempt()
        val microphoneGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        when (
            lockedAcceptAction(
                videoPending = incomingCallViewModel.acceptAttempt?.awaitingCamera == true,
                microphoneGranted = microphoneGranted,
                microphonePermanentlyDenied = microphonePermanentlyDenied,
                microphoneStored = microphoneStoredResult,
                cameraGranted = context.hasCameraPermission(),
                keyguardLocked = context.keyguardLocked(),
            )
        ) {
            LockedAcceptAction.UnlockForCamera -> unlockForCameraOnly()
            LockedAcceptAction.Continue -> continueAcceptAfterKeyguard()
            LockedAcceptAction.MicrophoneDialog -> {
                micExplanationNeedsUnlock = true
                showMicExplanation = true
            }
            LockedAcceptAction.PermanentDenial -> showMicSettingsHint()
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
                        activity.runOnUiThread { continueAcceptAfterKeyguard() }
                    }

                    override fun onDismissCancelled() {
                        activity.runOnUiThread {
                            micExplanationNeedsUnlock = true
                            showMicExplanation = true
                        }
                    }

                    override fun onDismissError() {
                        activity.runOnUiThread {
                            val waitingForCamera = incomingCallViewModel.acceptAttempt?.awaitingCamera == true
                            if (waitingForCamera && !context.hasCameraPermission()) {
                                return@runOnUiThread
                            }
                            continueAcceptAfterKeyguard()
                        }
                    }
                }
            )
        } else {
            continueAcceptAfterKeyguard()
        }
    }

    with(incomingCallViewModel) {
        if (incomingCallState.shouldShowJoinCallAnywayDialog) {
            JoinAnywayDialog(
                onDismiss = {
                    sharedCallingViewModel.discardUnconfirmedCameraWish()
                    cancelJoinCallAnyway()
                },
                onConfirm = ::acceptCallAnyway,
            )
        }
    }
    LaunchedEffect(incomingCallViewModel.incomingCallState.flowState) {
        when (incomingCallViewModel.incomingCallState.flowState) {
            is IncomingCallState.FlowState.CallClosed -> {
                incomingCallViewModel.discardAttempt()
                sharedCallingViewModel.discardUnconfirmedCameraWish()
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
        sharedCallingViewModel.noteIncomingCall()
        val store = context.microphonePromptStore()
        microphonePermanentlyDenied = store?.isMicrophonePromptPermanentlyDenied()?.first() == true
        microphoneStoredResult = store?.microphonePromptResult()?.first() ?: MicrophoneStoredResult.Undecided
        microphonePromptLoaded = true
    }
    LaunchedEffect(sharedCallingViewModel.callState.callInstanceId) {
        incomingCallViewModel.onVisibleCall(sharedCallingViewModel.callState.callInstanceId)
    }
    LaunchedEffect(shouldTryToAnswerCallAutomatically, microphonePromptLoaded) {
        if (shouldTryToAnswerCallAutomatically && microphonePromptLoaded) {
            appLogger.d("IncomingCall - Trying to automatically accept the call")
            beginAccept()
        }
    }
    DisposableEffect(lifecycleOwner) {
        fun publishForeground() {
            sharedCallingViewModel.onCallViewForeground(
                resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                keyguardLocked = context.keyguardLocked(),
            )
        }
        val observer = LifecycleEventObserver { _, event ->
            publishForeground()
            if (event == Lifecycle.Event.ON_STOP) incomingCallViewModel.bringBackNotificationIfNeeded()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        publishForeground()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            sharedCallingViewModel.onCallViewForeground(resumed = false, keyguardLocked = false)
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
            declineCall = {
                sharedCallingViewModel.discardUnconfirmedCameraWish()
                incomingCallViewModel.declineCall()
            },
            acceptCall = {
                beginStandardAttempt()
                beginAccept()
            },
            acceptAudioOnly = {
                scope.launch {
                    incomingCallViewModel.beginAttempt(
                        callInstanceId = sharedCallingViewModel.callState.callInstanceId,
                        media = AcceptMedia.AUDIO,
                        explicit = true,
                    )
                    sharedCallingViewModel.rememberIncomingCamera(requested = false)
                    beginAccept()
                }
            },
            acceptWithVideo = {
                scope.launch {
                    val needsCameraDialog = incomingVideoAcceptStep(
                        cameraGranted = context.hasCameraPermission(),
                        keyguardLocked = context.keyguardLocked(),
                    ) != IncomingVideoAcceptStep.AnswerVideo
                    incomingCallViewModel.beginAttempt(
                        callInstanceId = sharedCallingViewModel.callState.callInstanceId,
                        media = AcceptMedia.VIDEO,
                        explicit = true,
                        awaitingCamera = needsCameraDialog,
                    )
                    if (!needsCameraDialog) {
                        sharedCallingViewModel.rememberIncomingCamera(requested = true)
                    }
                    beginAccept()
                }
            },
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
                incomingCallViewModel.discardAttempt()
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
                    incomingCallViewModel.discardAttempt()
                    persistMicResult(MicrophoneStoredResult.Denied)
                },
            ),
        )
    }
}

private fun android.content.Context.keyguardLocked(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

/** Unlocks without the microphone dialog. Failure does not answer and does not store Denied. */
private fun android.app.Activity.dismissKeyguardThen(onUnlocked: () -> Unit, onFailed: () -> Unit) {
    val keyguard = getSystemService(KeyguardManager::class.java)
    if (keyguard == null || !keyguard.isKeyguardLocked || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        onUnlocked()
        return
    }
    keyguard.requestDismissKeyguard(
        this,
        object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                runOnUiThread(onUnlocked)
            }

            override fun onDismissCancelled() {
                runOnUiThread(onFailed)
            }

            override fun onDismissError() {
                runOnUiThread(onFailed)
            }
        },
    )
}

private fun android.content.Context.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED



@Composable
internal fun IncomingCallContent(
    callState: CallState,
    toggleMute: () -> Unit,
    toggleVideo: () -> Unit,
    declineCall: () -> Unit,
    acceptCall: () -> Unit,
    acceptAudioOnly: () -> Unit = acceptCall,
    acceptWithVideo: () -> Unit = acceptCall,
    onVideoPreviewCreated: (view: View) -> Unit,
    onSelfClearVideoPreview: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit,
    previewShowsAvatarPicture: Boolean = false,
) {
    BackHandler {
        // DO NOTHING
    }
    val groupCallerName = if (callState.conversationTypeForCall == ConversationTypeForCall.Conference) {
        callState.callerName
    } else {
        null
    }
    // Audio and group calls keep decline, microphone, camera, accept.
    // A 1:1 video call rings with decline, audio only, with video.
    val cameraPermissionClick = rememberCallingCameraClick(
        onCameraButtonClicked = toggleVideo,
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    val context = LocalContext.current
    val cameraClick = {
        when (ringingCameraGate(cameraGranted = context.hasCameraPermission(), keyguardLocked = context.keyguardLocked())) {
            RingingCameraGate.ToggleNow -> cameraPermissionClick()
            RingingCameraGate.UnlockThenAsk -> {
                val activity = context.getActivity()
                if (activity == null) {
                    cameraPermissionClick()
                } else {
                    activity.dismissKeyguardThen(
                        onUnlocked = cameraPermissionClick,
                        onFailed = { },
                    )
                }
            }
        }
    }
    val decline = NovaHaloButton(
        icon = R.drawable.ic_call_reject,
        label = stringResource(R.string.calling_halo_decline),
        contentDescription = stringResource(R.string.calling_halo_decline),
        style = NovaHaloButtonStyle.Danger,
        onClick = declineCall,
    )
    val oneToOneVideo = novaHaloIncomingOneToOneVideo(
        isIncomingVideo = callState.isIncomingVideo,
        oneToOne = callState.conversationTypeForCall == ConversationTypeForCall.OneOnOne,
        conversationTypeKnown = callState.conversationTypeKnown,
    )
    val buttons = if (oneToOneVideo) {
        listOf(
            decline,
            NovaHaloButton(
                icon = R.drawable.ic_call_accept,
                label = stringResource(R.string.calling_halo_audio_only),
                contentDescription = stringResource(R.string.calling_halo_audio_only),
                style = NovaHaloButtonStyle.Neutral,
                onClick = acceptAudioOnly,
            ),
            NovaHaloButton(
                icon = R.drawable.ic_camera_on,
                label = stringResource(R.string.calling_halo_with_video),
                contentDescription = stringResource(R.string.calling_halo_with_video),
                style = NovaHaloButtonStyle.Accept,
                onClick = acceptWithVideo,
            ),
        )
    } else {
        listOf(
            decline,
            novaHaloMicButton(isMuted = callState.isMuted ?: true, onClick = toggleMute, muteLabel = false),
            novaHaloCameraButton(
                isCameraOn = novaHaloCameraShown(
                    cameraOn = callState.isCameraOn,
                    cameraRequested = callState.cameraRequested,
                    established = false,
                ),
                onClick = cameraClick,
            ),
            NovaHaloButton(
                icon = R.drawable.ic_call_accept,
                label = stringResource(R.string.calling_halo_accept),
                contentDescription = stringResource(R.string.calling_halo_accept),
                style = NovaHaloButtonStyle.Accept,
                onClick = acceptCall,
            ),
        )
    }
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

    // The self camera starts only when novaHaloMayStartSelfPreview is true.
    // That is outgoing && cameraOn. Incoming (ringing, or accepted before connect) is never
    // outgoing, so this branch does not run and CameraPreviewBuilder is not created.
    // The callbacks stay here so this screen still wires setVideoPreview for the ViewModel.
    if (novaHaloMayStartSelfPreview(outgoing = false, cameraOn = callState.isCameraOn)) {
        CallVideoPreview(
            isCameraOn = callState.isCameraOn,
            onVideoPreviewCreated = onVideoPreviewCreated,
            onSelfClearVideoPreview = onSelfClearVideoPreview,
        )
    }
    // 58761 hid the contact photo whenever the camera status was set. The initials circle stays.
    val passContactPhoto = novaHaloPassContactPhoto(callState.isCameraOn)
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
    )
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
