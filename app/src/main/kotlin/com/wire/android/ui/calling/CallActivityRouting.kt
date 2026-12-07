/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.wire.android.ui.calling

import android.content.Intent
import android.os.Bundle
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.kalium.logic.data.user.UserId

/** Immutable input consumed by the call Activity composition root. */
data class CallActivityRequest(
    val userId: UserId,
    val conversationId: ConversationId,
    val screen: CallActivityScreen,
    val shouldAnswerCall: Boolean,
    /** Identifies one outgoing start request (kept across recreation with the intent); null for other intents. */
    val requestId: String? = null,
)

sealed interface CallActivityScreen {
    data class Starting(val type: StartingCallScreenType) : CallActivityScreen
    data object Ongoing : CallActivityScreen
}

enum class CallActivityDestination {
    STARTING,
    ONGOING,
}

/**
 * A "return to the call" intent carries no request id. For the same conversation and screen it keeps the id of the
 * request on screen, so it shows that attempt's view model instead of starting a fresh one.
 */
internal fun CallActivityRequest.keepingRequestIdOf(previous: CallActivityRequest?): CallActivityRequest =
    if (requestId == null && previous?.requestId != null && previous.conversationId == conversationId && previous.screen == screen) {
        copy(requestId = previous.requestId)
    } else {
        this
    }

/**
 * Nova foreground ringing: an automatically opened ringing screen (not one opened by a tap). It keeps the attempt it was
 * checked for until its first frame, never switches accounts, and stays capture-protected while it rings. [token] is
 * the start reservation (null after the activity was recreated); [verified] is set once the check right before
 * showing passed.
 */
data class NovaAutoRing(
    val userId: UserId,
    val conversationId: ConversationId,
    val attemptId: String?,
    val token: String?,
    val verified: Boolean = false,
) {
    /** The request shows exactly this ringing screen. */
    fun matches(request: CallActivityRequest): Boolean =
        request.userId == userId && request.conversationId == conversationId &&
                request.screen == CallActivityScreen.Starting(StartingCallScreenType.Incoming)

    /** Saved with the activity state, so a recreated activity follows the same rules (checked again before showing). */
    fun writeTo(bundle: Bundle) {
        bundle.putString(STATE_USER_ID, userId.toString())
        bundle.putString(STATE_CONVERSATION_ID, conversationId.toString())
        bundle.putString(STATE_ATTEMPT_ID, attemptId)
    }

    companion object {
        private const val STATE_USER_ID = "nova_auto_ring_user_id"
        private const val STATE_CONVERSATION_ID = "nova_auto_ring_conversation_id"
        private const val STATE_ATTEMPT_ID = "nova_auto_ring_attempt_id"

        fun readFrom(bundle: Bundle?, mapper: QualifiedIdMapper): NovaAutoRing? {
            val userId = bundle?.getString(STATE_USER_ID) ?: return null
            val conversationId = bundle.getString(STATE_CONVERSATION_ID) ?: return null
            return runCatching {
                NovaAutoRing(
                    userId = mapper.fromStringToQualifiedID(userId),
                    conversationId = mapper.fromStringToQualifiedID(conversationId),
                    attemptId = bundle.getString(STATE_ATTEMPT_ID),
                    token = null,
                )
            }.getOrNull()
        }
    }
}

/**
 * Nova foreground ringing: an automatically opened intent may only show a ringing screen that does not answer by
 * itself, and only if its reservation confirms it ([confirm] is not asked otherwise).
 */
internal fun CallActivityRequest.novaMayShowAutoRing(confirm: () -> Boolean): Boolean =
    screen == CallActivityScreen.Starting(StartingCallScreenType.Incoming) && !shouldAnswerCall && confirm()

/**
 * The only parser for call routing intents.
 *
 * Both initial launch and [android.app.Activity.onNewIntent] go through this boundary, so a
 * malformed replacement intent can never partially update an existing call session.
 */
internal fun Intent.toCallActivityRequest(
    destination: CallActivityDestination,
    qualifiedIdMapper: QualifiedIdMapper,
): CallActivityRequest? {
    val userId = getStringExtra(CallActivity.EXTRA_USER_ID)
    val conversationId = getStringExtra(CallActivity.EXTRA_CONVERSATION_ID)
    val screen = when (destination) {
        CallActivityDestination.STARTING -> getStringExtra(CallActivity.EXTRA_SCREEN_TYPE)
            ?.let(StartingCallScreenType::byName)
            ?.let(CallActivityScreen::Starting)

        CallActivityDestination.ONGOING -> CallActivityScreen.Ongoing
    }

    return if (userId == null || conversationId == null || screen == null) {
        null
    } else {
        runCatching {
            CallActivityRequest(
                userId = qualifiedIdMapper.fromStringToQualifiedID(userId),
                conversationId = qualifiedIdMapper.fromStringToQualifiedID(conversationId),
                screen = screen,
                shouldAnswerCall = getBooleanExtra(CallActivity.EXTRA_SHOULD_ANSWER_CALL, false),
                requestId = getStringExtra(CallActivity.EXTRA_REQUEST_ID),
            )
        }.getOrNull()
    }
}

/**
 * One screen of StartingCallActivity, made from exactly one immutable request; it is the AnimatedContent target.
 * A new request (other direction, conversation, request id or auto-answer) is a new slot; the leaving slot keeps
 * only its own request and is inactive, so it never reads the new request, creates a view model, starts or answers.
 */
internal data class StartingCallSlot(
    val type: StartingCallScreenType,
    val userId: UserId,
    val conversationId: ConversationId,
    val requestId: String?,
    val shouldAnswerCall: Boolean,
) {
    /** Only an outgoing slot creates the outgoing view model, which starts (or joins) the call. */
    val startsOutgoingCall: Boolean get() = type == StartingCallScreenType.Outgoing

    /** Only an incoming slot whose own request asked for it answers by itself. */
    val answersAutomatically: Boolean get() = type == StartingCallScreenType.Incoming && shouldAnswerCall
}

/** The slot StartingCallActivity shows for [request] (its AnimatedContent target), made only from that request. */
internal fun startingCallSlot(request: CallActivityRequest): StartingCallSlot? =
    (request.screen as? CallActivityScreen.Starting)?.type?.let { type ->
        StartingCallSlot(type, request.userId, request.conversationId, request.requestId, request.shouldAnswerCall)
    }

/**
 * What call content may do: only the active content (the AnimatedContent target) may answer by itself, ask for
 * permissions, register its end screen or report drawn content. A leaving slot may do none of it.
 */
internal fun novaSlotMayAutoAnswer(shouldAnswerCall: Boolean, active: Boolean): Boolean = shouldAnswerCall && active

internal fun novaSlotMayReportDrawn(active: Boolean): Boolean = active

/**
 * Nova foreground ringing: the call window is capture-protected while an automatically opened ringing screen rings,
 * whatever the account's screenshot setting; otherwise the setting decides (unknown: not yet protected, as before).
 */
internal fun novaCaptureProtected(autoRingingShown: Boolean, screenshotSettingEnabled: Boolean?): Boolean =
    autoRingingShown || screenshotSettingEnabled == true
