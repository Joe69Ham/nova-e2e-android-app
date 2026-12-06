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

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.model.ImageAsset
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.WireActivity
import com.wire.android.ui.calling.getOutgoingCallIntent
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.theme.WireTheme
import com.wire.android.util.deeplink.DeepLinkProcessor
import com.wire.android.util.permission.rememberRecordAudioPermissionFlow
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import java.util.Date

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
    )
}

/**
 * Shows [state] for the call in [conversationId] and runs its actions: Close and the 2.5 s timer finish the
 * call activity as before; Message opens the conversation; Call back starts a new call to the same
 * conversation through the normal outgoing call screen (microphone permission first).
 */
@Composable
fun NovaCallEndHost(
    state: NovaCallEndState,
    conversationId: ConversationId,
    callState: CallState,
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val close: () -> Unit = { activity.finishAndRemoveTask() }
    val openConversation: () -> Unit = {
        activity.finishAndRemoveTask()
        appContext.startActivity(novaOpenConversationIntent(appContext, conversationId, state.selfUserId))
    }
    val callBackFlow = rememberRecordAudioPermissionFlow(
        onPermissionGranted = {
            // Finish first: the outgoing screen lives in the single-instance StartingCallActivity. A new intent to a
            // running instance would only reach this ended screen again; a finishing instance is not reused.
            activity.finishAndRemoveTask()
            appContext.startActivity(getOutgoingCallIntent(appContext, conversationId.toString(), state.selfUserId.toString()))
        },
        onPermissionDenied = { appLogger.i("NovaCallEnd: microphone permission denied, call back skipped") },
        // The conversation's call button shows the usual settings hint.
        onPermissionPermanentlyDenied = openConversation,
    )
    val currentClose by rememberUpdatedState(close)
    BackHandler { currentClose() }
    LaunchedEffect(state) {
        novaCallEndAutoClose(state.kind) { currentClose() }
    }
    if (state.kind == NovaCallEndKind.Missed) {
        // A missed call stays until a tap. It must not keep the display on until then.
        DisposableEffect(activity) {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { }
        }
    }
    NovaCallEndContent(
        name = callDisplayName(callState.conversationName),
        avatarAsset = callState.avatarAssetId,
        accentId = callState.accentId,
        kind = state.kind,
        detail = novaCallEndDetail(context, state),
        onCallBack = callBackFlow::launch,
        onMessage = openConversation,
        onClose = close,
    )
}

/** Duration for an ended call, local time of day (12 or 24 h as set on the phone) for a missed call. */
private fun novaCallEndDetail(context: Context, state: NovaCallEndState): String? = when (state.kind) {
    NovaCallEndKind.Ended -> state.durationMs?.let(::novaCallEndDuration)
    NovaCallEndKind.Missed -> DateFormat.getTimeFormat(context).format(Date(state.endedAt.toEpochMilliseconds()))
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
