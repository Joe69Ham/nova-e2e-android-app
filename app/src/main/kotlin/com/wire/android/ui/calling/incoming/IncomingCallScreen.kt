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

import com.wire.android.ui.calling.common.NovaHaloEndedStage
import com.wire.android.ui.calling.common.novaHaloDismissKeyguardThen
import com.wire.android.ui.calling.common.novaHaloOpenConversation
import com.wire.android.ui.calling.common.novaHaloOpenConversationThenFinish
import com.wire.android.ui.calling.CallActivity
import com.wire.android.ui.calling.common.novaHaloIncomingEndedOnScreen
import com.wire.android.ui.calling.common.novaHaloShowIncomingOverLock
import com.wire.android.ui.calling.common.rememberNovaHaloCallBack
import com.wire.android.ui.calling.common.novaHaloTimeOfDay
import com.wire.android.ui.calling.common.NovaHaloButton
import com.wire.android.ui.calling.common.NovaHaloButtonStyle
import com.wire.android.ui.calling.common.NovaHaloMinimiseButton
import com.wire.android.ui.calling.common.NovaHaloPhase
import com.wire.android.ui.calling.common.NovaHaloQuickReplySheet
import com.wire.android.ui.calling.common.NovaHaloStage
import com.wire.android.util.permission.rememberCameraPermissionFlow
import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.BottomSheetDefaults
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
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.HandleActions
import com.wire.android.ui.common.MembershipQualifierLabel
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
import com.wire.android.ui.common.bottomsheet.WireBottomSheetDefaults
import com.wire.android.ui.common.bottomsheet.WireBottomSheetScaffold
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

    var acceptAttemptId by remember { mutableStateOf<Long?>(null) }
    var acceptCameraGranted by remember { mutableStateOf(false) }

    val audioPermissionCheck = AudioPermissionCheckFlow(
        onAcceptCall = {
            persistMicResult(MicrophoneStoredResult.Granted, permanentlyDenied = false)
            val attemptId = acceptAttemptId ?: return@AudioPermissionCheckFlow
            // Die Kamera schreibt das ViewModel, und nur für diesen Versuch. Ein verworfenes Ergebnis kommt hier nicht an.
            incomingCallViewModel.onAcceptPermission(
                attemptId = attemptId,
                microphoneGranted = true,
                cameraGranted = acceptCameraGranted,
            )
        },
        onPermissionDenied = {
            persistMicResult(MicrophoneStoredResult.Denied)
            acceptAttemptId?.let(incomingCallViewModel::abandonAccept)
            showMicSettingsHint()
        },
        onPermanentPermissionDecline = {
            persistMicResult(MicrophoneStoredResult.Denied, permanentlyDenied = true)
            acceptAttemptId?.let(incomingCallViewModel::abandonAccept)
            showMicSettingsHint()
        }
    )

    fun beginMicPermission() {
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
            LockScreenAcceptDecision.ShowPermanentDenial -> {
                acceptAttemptId?.let(incomingCallViewModel::abandonAccept)
                showMicSettingsHint()
            }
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

    fun beginAudioAccept() {
        val attemptId = incomingCallViewModel.reserveAccept(withVideo = false) ?: return
        acceptAttemptId = attemptId
        acceptCameraGranted = false
        beginMicPermission()
    }

    fun onVideoPermission(attemptId: Long, cameraGranted: Boolean) {
        if (!incomingCallViewModel.isAcceptAttemptCurrent(attemptId)) return
        acceptAttemptId = attemptId
        acceptCameraGranted = cameraGranted
        beginMicPermission()
    }

    with(incomingCallViewModel) {
        if (incomingCallState.shouldShowJoinCallAnywayDialog) {
            JoinAnywayDialog(
                onDismiss = ::dismissJoinCallAnywayDialog,
                onConfirm = ::acceptCallAnyway,
            )
        }
    }
    // Nova E2E Variante D: Anrufer hat aufgelegt, bevor angenommen wurde → „Verpasster Anruf · Uhrzeit“,
    // bleibt stehen bis Zurückrufen, Nachricht oder Schließen (Joe, 01.12.). Ob verpasst, entscheidet das ViewModel
    // aus Kaliums Abschlussgrund (nicht bei Ablehnen, „woanders angenommen“ oder Gruppen).
    var missedAt by remember { mutableStateOf<String?>(null) }
    var chatOpenFailed by remember { mutableStateOf(false) }
    var keyguardLocked by remember { mutableStateOf(activity.keyguardLocked()) }
    val incomingState = incomingCallViewModel.incomingCallState
    fun leaveLockScreenIfRingingEnded() {
        val stillRinging = incomingCallViewModel.incomingCallState.flowState is IncomingCallState.FlowState.Default
        if (novaHaloShowIncomingOverLock(stillRinging)) return
        keyguardLocked = activity.keyguardLocked()
        (activity as? CallActivity)?.setUpCallingFlags(showWhenLocked = false)
    }
    LaunchedEffect(incomingState.flowState, incomingState.missedCheckDone, incomingState.closedByQuickReply) {
        leaveLockScreenIfRingingEnded()
        when (incomingState.flowState) {
            is IncomingCallState.FlowState.CallClosed -> {
                // Schnellantwort: nicht selbst schließen. Chat-Öffnen oder der Fehlerdialog tun das.
                if (incomingState.closedByQuickReply) return@LaunchedEffect
                if (incomingState.missedCheckDone) {
                    val showMissed = incomingState.missedCall &&
                        novaHaloIncomingEndedOnScreen(leftRinging = true, keyguardLocked = keyguardLocked)
                    if (showMissed) {
                        missedAt = novaHaloTimeOfDay(context)
                    } else {
                        activity.finishAndRemoveTask()
                    }
                }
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
            beginAudioAccept()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) incomingCallViewModel.bringBackNotificationIfNeeded()
            if (event == Lifecycle.Event.ON_RESUME) leaveLockScreenIfRingingEnded()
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
            is IncomingCallViewActions.RejectedWithMessage -> {
                // Entsperren ist schon passiert. Scheitert der Chat-Start, bleibt kein totes Klingeln stehen.
                novaHaloDismissKeyguardThen(activity) {
                    val opened = novaHaloOpenConversation(
                        activity,
                        action.conversationId.toString(),
                        incomingCallViewModel.currentAccount.toString(),
                    )
                    if (opened) {
                        activity.finishAndRemoveTask()
                    } else {
                        chatOpenFailed = true
                    }
                }
            }
            is IncomingCallViewActions.QuickReplyFailed -> {
                // Der Dialog liest quickReplyFailed. Hier nichts schließen.
            }
        }
    }

    PermissionPermanentlyDeniedDialog(
        dialogState = permissionPermanentlyDeniedDialogState,
        hideDialog = permissionPermanentlyDeniedDialogState::dismiss
    )

    val endedOnScreen = novaHaloIncomingEndedOnScreen(
        leftRinging = incomingState.flowState !is IncomingCallState.FlowState.Default,
        keyguardLocked = keyguardLocked,
    )
    missedAt?.let { time ->
        if (!endedOnScreen) return
        val callState = sharedCallingViewModel.callState
        val openChat = {
            novaHaloOpenConversationThenFinish(
                activity,
                callState.conversationId.toString(),
                incomingCallViewModel.currentAccount.toString()
            )
        }
        val callBack = rememberNovaHaloCallBack(
            activity = activity,
            conversationId = callState.conversationId.toString(),
            userId = incomingCallViewModel.currentAccount.toString(),
            finishAfterStart = false,
            onPermissionPermanentlyDenied = ::showMicSettingsHint,
        )
        NovaHaloEndedStage(
            name = callDisplayName(callState.conversationName),
            avatarAsset = callState.avatarAssetId,
            accentId = callState.accentId,
            missed = true,
            detail = time,
            onCallBack = callBack,
            onMessage = openChat,
            onClose = { activity.finishAndRemoveTask() },
        )
        return
    }

    if (incomingState.closedByQuickReply && incomingState.flowState is IncomingCallState.FlowState.CallClosed) {
        // Gesperrt: kein Name, kein Bild, kein Fehler über der Sperre. Nach dem Entsperren prüft die Wiederaufnahme erneut.
        if (!endedOnScreen) return
        val callState = sharedCallingViewModel.callState
        if (incomingState.quickReplyFailed || chatOpenFailed) {
            QuickReplyProblemDialog(
                declined = incomingState.quickReplyFailed,
                chatFailed = chatOpenFailed && !incomingState.quickReplyFailed,
                onClose = { activity.finishAndRemoveTask() },
            )
        }
        NovaHaloStage(
            name = callDisplayName(callState.conversationName),
            status = stringResource(R.string.calling_halo_call_ended_plain),
            avatarAsset = callState.avatarAssetId,
            accentId = callState.accentId,
            phase = NovaHaloPhase.Dimmed,
            buttons = listOf(
                NovaHaloButton(
                    icon = com.wire.android.ui.common.R.drawable.ic_keyboard_arrow_down,
                    label = stringResource(R.string.calling_halo_close),
                    contentDescription = stringResource(R.string.calling_halo_close),
                    style = NovaHaloButtonStyle.Neutral,
                    onClick = { activity.finishAndRemoveTask() },
                )
            ),
        )
        return
    }

    if (incomingState.quickReplyFailed) {
        QuickReplyProblemDialog(
            declined = false,
            chatFailed = false,
            onClose = incomingCallViewModel::dismissQuickReplyFailure,
        )
    }

    with(sharedCallingViewModel) {
        IncomingCallContent(
            callState = callState,
            buttonsEnabled = !incomingCallViewModel.incomingCallState.actionsLocked,
            declineCall = incomingCallViewModel::declineCall,
            // Erst entsperren. Bricht der Nutzer ab, bleibt das Klingeln bedienbar und es wird nichts gesendet.
            declineWithMessage = { text ->
                novaHaloDismissKeyguardThen(activity) {
                    incomingCallViewModel.declineWithMessage(text)
                }
            },
            onReserveAccept = incomingCallViewModel::reserveAccept,
            onAudioAccept = ::beginAudioAccept,
            onVideoPermission = ::onVideoPermission,
            onAbandonAccept = incomingCallViewModel::abandonAccept,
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

    if (showMicExplanation) {
        WireDialog(
            title = stringResource(R.string.microphone_permission_prompt_title),
            text = stringResource(R.string.microphone_permission_prompt_message),
            onDismiss = {
                showMicExplanation = false
                persistMicResult(MicrophoneStoredResult.Denied)
                acceptAttemptId?.let(incomingCallViewModel::abandonAccept)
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
                    acceptAttemptId?.let(incomingCallViewModel::abandonAccept)
                },
            ),
        )
    }
}

private fun android.content.Context.keyguardLocked(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

/**
 * Video startet nur nach der ausdrücklichen Wahl „Mit Video“.
 * Benachrichtigung, „Annehmen“ und „Nur Audio“ bleiben bei false, unabhängig vom Kamera-Snapshot.
 */
internal fun incomingAnswerEnablesCamera(explicitVideoChoice: Boolean): Boolean = explicitVideoChoice

@Composable
private fun QuickReplyProblemDialog(declined: Boolean, chatFailed: Boolean, onClose: () -> Unit) {
    val title = when {
        chatFailed -> R.string.calling_halo_chat_open_failed_title
        declined -> R.string.calling_halo_reply_failed_title
        else -> R.string.calling_halo_decline_failed_title
    }
    val text = when {
        chatFailed -> R.string.calling_halo_chat_open_failed_message
        declined -> R.string.calling_halo_reply_failed_message
        else -> R.string.calling_halo_decline_failed_message
    }
    WireDialog(
        title = stringResource(title),
        text = stringResource(text),
        onDismiss = onClose,
        optionButton1Properties = WireDialogButtonProperties(
            text = stringResource(R.string.label_ok),
            onClick = onClose,
            type = WireDialogButtonType.Primary,
        ),
    )
}

@Composable
private fun IncomingCallContent(
    callState: CallState,
    buttonsEnabled: Boolean = true,
    declineCall: () -> Unit,
    declineWithMessage: (String) -> Unit,
    onReserveAccept: (Boolean) -> Long? = { null },
    onAudioAccept: () -> Unit = {},
    onVideoPermission: (attemptId: Long, cameraGranted: Boolean) -> Unit = { _, _ -> },
    onAbandonAccept: (Long) -> Unit = {},
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onMinimiseScreen: () -> Unit,
    previewShowsAvatarPicture: Boolean = false,
) {
    BackHandler {
        // DO NOTHING
    }
    // Nova E2E Variante D (Joe, 01.12.): kein eigenes Kamerabild vor dem Annehmen – die Kamera startet erst im Gespräch.
    // Grok-Befund (übertragen von iOS): „Nur Audio“ schaltet isCameraOn vor dem Annehmen aus – ohne Merker sprang die
    // Ansicht kurz auf „Eingehender Anruf“ mit Ablehnen/Nachricht/Annehmen. Einmal Video, bleibt Video bis zum Annehmen.
    var startedAsVideo by remember { mutableStateOf(callState.isCameraOn) }
    LaunchedEffect(callState.isCameraOn) { if (callState.isCameraOn) startedAsVideo = true }
    val incomingVideo = startedAsVideo || callState.isCameraOn
    val groupCallerName = if (callState.conversationTypeForCall == ConversationTypeForCall.Conference) {
        callState.callerName
    } else {
        null
    }
    var showQuickReplies by remember { mutableStateOf(false) }
    var cameraAttempt by remember { mutableStateOf(0L) }

    val cameraPermissionCheck = rememberCameraPermissionFlow(
        onPermissionGranted = {
            // Kein Schreiben hier. Nur der reservierte Versuch darf danach Mikrofon und Kamera zusammen annehmen.
            onVideoPermission(cameraAttempt, true)
        },
        // Ohne Kamera-Erlaubnis trotzdem annehmen, nur ohne Video
        onPermissionDenied = {
            onVideoPermission(cameraAttempt, false)
        },
        onPermissionPermanentlyDenied = {
            onAbandonAccept(cameraAttempt)
            onCameraPermissionPermanentlyDenied()
        },
    )

    val decline = NovaHaloButton(
        icon = R.drawable.ic_call_reject,
        label = stringResource(R.string.calling_halo_decline),
        contentDescription = stringResource(R.string.calling_halo_decline),
        style = NovaHaloButtonStyle.Danger,
        onClick = declineCall,
        enabled = buttonsEnabled,
    )
    val buttons = if (incomingVideo) {
        listOf(
            decline,
            NovaHaloButton(
                icon = R.drawable.ic_call_accept,
                label = stringResource(R.string.calling_halo_audio_only),
                contentDescription = stringResource(R.string.calling_halo_audio_only),
                style = NovaHaloButtonStyle.Neutral,
                enabled = buttonsEnabled,
                onClick = onAudioAccept,
            ),
            NovaHaloButton(
                icon = com.wire.android.ui.common.R.drawable.ic_video_call,
                label = stringResource(R.string.calling_halo_with_video),
                contentDescription = stringResource(R.string.calling_halo_with_video),
                style = NovaHaloButtonStyle.Accept,
                enabled = buttonsEnabled,
                onClick = {
                    val attemptId = onReserveAccept(true) ?: return@NovaHaloButton
                    cameraAttempt = attemptId
                    cameraPermissionCheck.launch()
                },
            ),
        )
    } else {
        listOf(
            decline,
            NovaHaloButton(
                icon = R.drawable.ic_conversation,
                label = stringResource(R.string.calling_halo_message),
                contentDescription = stringResource(R.string.calling_halo_decline_with_message),
                style = NovaHaloButtonStyle.Neutral,
                enabled = buttonsEnabled,
                onClick = { showQuickReplies = true },
            ),
            NovaHaloButton(
                icon = R.drawable.ic_call_accept,
                label = stringResource(R.string.calling_halo_accept),
                contentDescription = stringResource(R.string.calling_halo_accept),
                style = NovaHaloButtonStyle.Accept,
                enabled = buttonsEnabled,
                onClick = onAudioAccept,
            ),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NovaHaloStage(
            name = callDisplayName(callState.conversationName),
            status = when {
                groupCallerName != null -> ringingSubtitle(groupCallerName, callState.conversationTypeForCall)
                incomingVideo -> stringResource(R.string.calling_halo_incoming_video_call)
                else -> stringResource(R.string.calling_halo_incoming_call)
            },
            avatarAsset = callState.avatarAssetId,
            accentId = callState.accentId,
            phase = NovaHaloPhase.Ringing,
            buttons = buttons,
            showPictureInPreview = previewShowsAvatarPicture,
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

        if (showQuickReplies) {
            NovaHaloQuickReplySheet(
                onDismiss = { showQuickReplies = false },
                onSend = { text ->
                    showQuickReplies = false
                    declineWithMessage(text)
                },
            )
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
        declineCall = { },
        declineWithMessage = { },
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
        declineCall = { },
        declineWithMessage = { },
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
        declineCall = { },
        declineWithMessage = { },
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
        declineCall = { },
        declineWithMessage = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { }
    )
}

@Preview(name = "Nova D incoming video", widthDp = 412, heightDp = 915)
@Composable
fun PreviewNovaHaloIncomingVideo() = WireTheme {
    IncomingCallContent(
        callState = CallState(
            conversationId = ConversationId("value", "domain"),
            conversationName = ConversationName.Known("Sarah Miller"),
            conversationTypeForCall = ConversationTypeForCall.OneOnOne,
            isCameraOn = true,
        ),
        declineCall = { },
        declineWithMessage = { },
        onCameraPermissionPermanentlyDenied = { },
        onMinimiseScreen = { },
    )
}

@Preview(name = "Nova D call ended", widthDp = 412, heightDp = 915)
@Composable
fun PreviewNovaHaloCallEnded() = WireTheme {
    NovaHaloEndedStage(
        name = "Sarah Miller", avatarAsset = null, accentId = 1, missed = false, detail = "04:27",
        onCallBack = { }, onMessage = { }, onClose = { },
    )
}

@Preview(name = "Nova D missed call", widthDp = 412, heightDp = 915)
@Composable
fun PreviewNovaHaloMissedCall() = WireTheme {
    NovaHaloEndedStage(
        name = "Sarah Miller", avatarAsset = null, accentId = 1, missed = true, detail = "9:38",
        onCallBack = { }, onMessage = { }, onClose = { },
    )
}

@Preview(name = "Nova D quick replies", widthDp = 412, heightDp = 915)
@Composable
fun PreviewNovaHaloQuickReplies() = WireTheme {
    NovaHaloQuickReplySheet(onDismiss = { }, onSend = { })
}
