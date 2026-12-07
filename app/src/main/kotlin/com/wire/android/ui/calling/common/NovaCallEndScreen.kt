/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.model.ImageAsset
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.WireActivity
import com.wire.android.ui.calling.CallActivity
import com.wire.android.ui.calling.novaSlotMayReportDrawn
import com.wire.android.ui.calling.getOutgoingCallIntent
import com.wire.android.ui.calling.newOutgoingCallRequestId
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.theme.WireTheme
import com.wire.android.util.deeplink.DeepLinkProcessor
import com.wire.android.util.permission.rememberRecordAudioPermissionFlow
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId

/** Status line of the ended, declined and no answer screens: white at 60 %. */
internal val NovaCallEndStatusColor = Color.White.copy(alpha = 0.6f)

/**
 * Nova end screen (iOS NovaCallEndedViewController): the Design D stage with the circle dimmed at 36 %,
 * name, accent line and the end status, and the glass card with the E2E line and
 * Call back · Message · Close. [detail] is the duration ("01:23") for an ended call and the time of day
 * ("14:05") for a missed call; null leaves the status without it.
 */
@Composable
fun NovaCallEndContent(
    name: String,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    kind: NovaCallEndKind,
    detail: String?,
    onCallBack: () -> Unit,
    onMessage: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = when (kind) {
        NovaCallEndKind.Ended -> detail?.let { stringResource(R.string.calling_nova_end_ended_duration, it) }
            ?: stringResource(R.string.calling_nova_end_ended)
        NovaCallEndKind.Declined -> stringResource(R.string.calling_nova_end_declined)
        NovaCallEndKind.NoAnswer -> stringResource(R.string.calling_nova_end_no_answer)
        NovaCallEndKind.Missed -> detail?.let { stringResource(R.string.calling_nova_end_missed_time, it) }
            ?: stringResource(R.string.calling_nova_end_missed)
    }
    val callBack = stringResource(R.string.calling_nova_end_call_back)
    val message = stringResource(R.string.calling_nova_end_message)
    val close = stringResource(R.string.calling_nova_end_close)
    val buttons = listOf(
        NovaHaloButton(
            icon = R.drawable.ic_nova_annehmen,
            label = callBack,
            contentDescription = callBack,
            style = NovaHaloButtonStyle.Accept,
            onClick = onCallBack,
        ),
        NovaHaloButton(
            icon = R.drawable.ic_nova_nachricht,
            label = message,
            contentDescription = message,
            style = NovaHaloButtonStyle.Neutral,
            onClick = onMessage,
        ),
        NovaHaloButton(
            icon = R.drawable.ic_nova_schliessen,
            label = close,
            contentDescription = close,
            style = NovaHaloButtonStyle.Neutral,
            onClick = onClose,
        ),
    )
    NovaHaloStage(
        name = name,
        status = status,
        avatarAsset = avatarAsset,
        accentId = accentId,
        phase = NovaHaloPhase.Dimmed,
        buttons = buttons,
        modifier = modifier,
        statusColor = if (kind == NovaCallEndKind.Missed) NovaHalo.Red else NovaCallEndStatusColor,
        cardBorder = NovaHalo.EndCardBorder,
        circleToNameDp = NOVA_HALO_END_CIRCLE_TO_NAME_DP,
        glowFactor = NOVA_HALO_END_GLOW_FACTOR,
    )
}

/**
 * False for call content that is only leaving the screen (e.g. the old screen during the animated switch in
 * StartingCallActivity, or an old conversation in OngoingCallActivity). An end screen that is not active runs no
 * timer and ignores its actions, so it can never close the activity of the call that replaced it.
 */
val LocalNovaCallEndActive = compositionLocalOf { true }

/**
 * Shows [state] for the call in [conversationId] and runs its actions: Close and the 2.5 s timer finish the
 * call activity as before; Message opens the conversation; Call back starts a new call to the same
 * conversation through the normal outgoing call screen (microphone permission first).
 *
 * Binding: [isCurrent] says whether [state] is still the screen's current end (a new call replaces it); together
 * with [LocalNovaCallEndActive] it gates the timer and every action.
 *
 * Privacy: while this is the active end screen the activity clears the call window flags (show when locked,
 * dismiss keyguard, turn screen on, keep screen on); the activity alone writes them, from its current content.
 * On a locked device nothing is shown: the
 * screen closes at once, and the lock state is checked again on every resume (see [novaCallEndLockAction]).
 */
@Composable
fun NovaCallEndHost(
    state: NovaCallEndState,
    conversationId: ConversationId,
    callState: CallState,
    isCurrent: () -> Boolean = { true },
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalNovaCallEndActive.current
    val currentIsCurrent by rememberUpdatedState(isCurrent)
    val currentActive by rememberUpdatedState(active)
    val mayAct: () -> Boolean = { currentActive && currentIsCurrent() }
    val deviceLocked: () -> Boolean = { context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true }
    // Checked before the first frame (no name or photo is drawn on a locked device) and again on every resume.
    var lockAction by remember(state) { mutableStateOf(novaCallEndLockAction(deviceLocked())) }
    if (active) {
        // Only the active (current) end screen tells the activity; the activity alone derives and writes the call
        // window flags. Leaving this composition or becoming inactive only removes this screen's own registration.
        DisposableEffect(activity) {
            val owner = Any()
            (activity as? CallActivity)?.onNovaEndScreenShown(owner)
                ?: activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { (activity as? CallActivity)?.onNovaEndScreenGone(owner) }
        }
    }
    // Set while an action runs (the microphone prompt of Call back): the countdown pauses and nothing auto-closes.
    var actionStarted by rememberSaveable(state.endedAt.toEpochMilliseconds()) { mutableStateOf(false) }
    val close: () -> Unit = { if (mayAct()) activity.finishAndRemoveTask() }
    val openConversation: () -> Unit = {
        if (mayAct()) {
            activity.finishAndRemoveTask()
            appContext.startActivity(novaOpenConversationIntent(appContext, conversationId, state.selfUserId))
        }
    }
    val callBackFlow = rememberRecordAudioPermissionFlow(
        onPermissionGranted = {
            // Finish first: the outgoing screen lives in the single-instance StartingCallActivity. A new intent to a
            // running instance would only reach this ended screen again; a finishing instance is not reused.
            if (mayAct()) {
                activity.finishAndRemoveTask()
                appContext.startActivity(
                    getOutgoingCallIntent(
                        appContext,
                        conversationId.toString(),
                        state.selfUserId.toString(),
                        requestId = newOutgoingCallRequestId(),
                    )
                )
            }
        },
        onPermissionDenied = {
            appLogger.i("NovaCallEnd: microphone permission denied, call back skipped")
            actionStarted = false
        },
        // The conversation's call button shows the usual settings hint.
        onPermissionPermanentlyDenied = openConversation,
    )
    val currentClose by rememberUpdatedState(close)
    BackHandler(enabled = active) { currentClose() }
    // Visible time only: counts while resumed, keeps the rest across pauses and recreation, never restarts.
    var remainingMs by rememberSaveable(state.endedAt.toEpochMilliseconds()) { mutableLongStateOf(NOVA_CALL_END_AUTO_CLOSE_MS) }
    if (active) {
        // Once locked, the end screen is gone for good: it closes at once, also while stopped.
        LaunchedEffect(lockAction) {
            if (lockAction == NovaCallEndLockAction.CloseAtOnce && mayAct()) activity.finishAndRemoveTask()
        }
        // Leaves the composition (and is cancelled) as soon as this content is no longer the active one.
        LaunchedEffect(state.kind, state.endedAt, state.attemptId) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                lockAction = novaCallEndLockStays(lockAction, deviceLocked())
                if (lockAction == NovaCallEndLockAction.CloseAtOnce) return@repeatOnLifecycle
                // Count from the first frame drawn after this resume, with monotonic time.
                withFrameNanos { }
                novaCallEndAutoClose(
                    kind = state.kind,
                    remainingMs = { remainingMs },
                    setRemainingMs = { remainingMs = it },
                    nowMs = { SystemClock.elapsedRealtime() },
                    isPaused = { actionStarted },
                ) {
                    if (!actionStarted) currentClose()
                }
            }
        }
    }
    if (!active) {
        // Leaving content draws nothing personal: no name, photo, status or actions, and it is not registered,
        // so the activity treats it as gone.
        NovaHaloBackdrop()
        return
    }
    if (state.withdrawn) {
        // Another own client answered or declined this call after it was shown as missed: close, show nothing.
        LaunchedEffect(state) { if (mayAct()) activity.finishAndRemoveTask() }
    }
    if (lockAction == NovaCallEndLockAction.CloseAtOnce || state.withdrawn) {
        NovaHaloBackdrop()
        return
    }
    NovaCallEndContent(
        name = callDisplayName(callState.conversationName),
        avatarAsset = callState.avatarAssetId,
        accentId = callState.accentId,
        kind = state.kind,
        detail = novaCallEndDetail(state),
        onCallBack = {
            if (mayAct()) {
                actionStarted = true
                callBackFlow.launch()
            }
        },
        onMessage = openConversation,
        onClose = close,
    )
}

/** Duration (mm:ss, total minutes) for an ended call, local 24 h time of day for a missed call. */
private fun novaCallEndDetail(state: NovaCallEndState): String? = when (state.kind) {
    NovaCallEndKind.Ended -> state.durationMs?.let(::novaCallEndDuration)
    NovaCallEndKind.Missed -> novaCallEndTimeOfDay(state.endedAt)
    NovaCallEndKind.Declined,
    NovaCallEndKind.NoAnswer -> null
}

/** The same conversation deep link the message notifications open. */
private fun novaOpenConversationIntent(context: Context, conversationId: ConversationId, userId: UserId): Intent =
    Intent(context, WireActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        data = Uri.Builder()
            .scheme(DeepLinkProcessor.DEEP_LINK_SCHEME)
            .authority(DeepLinkProcessor.CONVERSATION_DEEPLINK_HOST)
            .appendPath(conversationId.toString())
            .appendQueryParameter(DeepLinkProcessor.USER_TO_USE_QUERY_PARAM, userId.toString())
            .build()
    }

@Preview(name = "Call ended", widthDp = 390, heightDp = 844)
@Composable
fun PreviewNovaCallEnded() = WireTheme {
    NovaCallEndContent(
        name = "Sarah Miller",
        avatarAsset = null,
        accentId = 1,
        kind = NovaCallEndKind.Ended,
        detail = "01:23",
        onCallBack = {},
        onMessage = {},
        onClose = {},
    )
}

@Preview(name = "Missed call", widthDp = 390, heightDp = 844)
@Composable
fun PreviewNovaCallMissed() = WireTheme {
    NovaCallEndContent(
        name = "Sarah Miller",
        avatarAsset = null,
        accentId = 1,
        kind = NovaCallEndKind.Missed,
        detail = "14:05",
        onCallBack = {},
        onMessage = {},
        onClose = {},
    )
}

/**
 * Nova foreground ringing: put into the active ringing content. After it has drawn two frames for Kalium attempt
 * [attemptId], the call activity may confirm exactly that attempt as shown (see CallActivity.onNovaRingingContentDrawn).
 * Leaving content never reports; a new attempt reports again with its own id.
 */
@Composable
fun NovaReportRingingContentDrawn(conversationId: ConversationId, attemptId: String?) {
    val activity = LocalActivity.current
    if (!novaSlotMayReportDrawn(LocalNovaCallEndActive.current) || attemptId == null) return
    LaunchedEffect(activity, conversationId, attemptId) {
        withFrameNanos { }
        withFrameNanos { }
        (activity as? CallActivity)?.onNovaRingingContentDrawn(conversationId, attemptId)
    }
}

/**
 * Put into call content (ringing, outgoing, ongoing). After that content has drawn two frames it tells the call
 * activity, which only then gives the call window flags back after an end screen (see NovaCallWindowController).
 */
@Composable
fun NovaReportCallContentDrawn() {
    val activity = LocalActivity.current
    // Leaving content (not the AnimatedContent target) never reports: its frame is the old call's.
    if (!novaSlotMayReportDrawn(LocalNovaCallEndActive.current)) return
    LaunchedEffect(activity) {
        withFrameNanos { }
        withFrameNanos { }
        (activity as? CallActivity)?.onNovaCallContentDrawn()
    }
}
