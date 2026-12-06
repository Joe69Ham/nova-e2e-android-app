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

import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.time.Instant

/** The four Nova end screens (iOS NovaCallEndedViewController). */
enum class NovaCallEndKind {
    /** A connected 1:1 call ended by either side. Status "Call ended · mm:ss". */
    Ended,

    /** The callee declined the own outgoing 1:1 call with the Nova decline signal. */
    Declined,

    /** The own outgoing 1:1 call ended unanswered and was not declined (timeout). */
    NoAnswer,

    /** An incoming 1:1 call rang here and was not answered. Stays until a tap. */
    Missed,
}

/** Everything the end screen decision looks at. Pure data, so the rule is testable without a call. */
data class NovaCallEndFacts(
    val isGroup: Boolean,
    val wasConnected: Boolean,
    val isOwnOutgoing: Boolean,
    val declinedByCallee: Boolean,
    val ownHangUpBeforeAnswer: Boolean,
    val answeredElsewhere: Boolean,
    /** An incoming call that rang here and closed without being answered or declined on this device. */
    val missedIncoming: Boolean,
)

/** Which end screen to show, or null to close the call screen right away as before. */
fun novaCallEndKind(facts: NovaCallEndFacts): NovaCallEndKind? = when {
    facts.isGroup -> null
    facts.answeredElsewhere -> null
    facts.wasConnected -> NovaCallEndKind.Ended
    facts.isOwnOutgoing && facts.ownHangUpBeforeAnswer -> null
    facts.isOwnOutgoing && facts.declinedByCallee -> NovaCallEndKind.Declined
    facts.isOwnOutgoing -> NovaCallEndKind.NoAnswer
    facts.missedIncoming -> NovaCallEndKind.Missed
    else -> null
}

/**
 * A shown end screen. [durationMs] is set for [NovaCallEndKind.Ended] (established until the screen saw the end),
 * [endedAt] is the moment the screen saw the end (time of day for [NovaCallEndKind.Missed]).
 * [selfUserId] is the account that opens the conversation or calls back.
 */
data class NovaCallEndState(
    val kind: NovaCallEndKind,
    val endedAt: Instant,
    val selfUserId: UserId,
    val durationMs: Long? = null,
)

/** Ended, declined and no answer close by themselves 2.5 s after they became visible. */
const val NOVA_CALL_END_AUTO_CLOSE_MS = 2_500L

fun novaCallEndAutoCloses(kind: NovaCallEndKind): Boolean = kind != NovaCallEndKind.Missed

/** After the own hang-up of a connected 1:1 call the ongoing screen waits this long for the close, then finishes. */
const val NOVA_CALL_END_HANG_UP_FALLBACK_MS = 3_000L

/** Waits the 2.5 s and closes; returns at once for a missed call, which stays until a tap. */
suspend fun novaCallEndAutoClose(kind: NovaCallEndKind, onClose: () -> Unit) {
    if (!novaCallEndAutoCloses(kind)) return
    delay(NOVA_CALL_END_AUTO_CLOSE_MS)
    onClose()
}

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val MILLIS_PER_SECOND = 1_000L

/** "01:23"; from one hour on "1:02:03". Negative input counts as zero. */
fun novaCallEndDuration(durationMs: Long): String {
    val total = durationMs.coerceAtLeast(0L) / MILLIS_PER_SECOND
    val hours = total / SECONDS_PER_HOUR
    val minutes = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = total % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

private fun NovaCallEndInfo.isGroup(): Boolean = conversationType != Conversation.Type.OneOnOne

/**
 * Outgoing screen: the own call closed without the own hang-up on this screen ([selfHungUp] false).
 * Unknown metadata closes as before.
 */
fun novaCallEndForOutgoing(
    info: NovaCallEndInfo?,
    selfHungUp: Boolean,
    selfUserId: UserId,
    now: Instant,
): NovaCallEndState? {
    if (info == null) return null
    val kind = novaCallEndKind(
        NovaCallEndFacts(
            isGroup = info.isGroup(),
            wasConnected = info.establishedTime != null,
            isOwnOutgoing = true,
            declinedByCallee = info.declinedByCallee,
            ownHangUpBeforeAnswer = selfHungUp,
            answeredElsewhere = info.answeredElsewhere,
            missedIncoming = false,
        )
    ) ?: return null
    return NovaCallEndState(kind = kind, endedAt = now, selfUserId = selfUserId, durationMs = info.durationUntil(now, kind))
}

/**
 * Incoming screen: the ringing call left the incoming list without Accept or Decline on this screen.
 * [sawRinging] is false when the screen never saw this call ring (opened for a call that was already gone).
 * A decline from the notification (REJECTED) and an answer from the notification are not missed.
 */
fun novaCallEndForIncoming(
    info: NovaCallEndInfo?,
    sawRinging: Boolean,
    selfUserId: UserId,
    now: Instant,
): NovaCallEndState? {
    if (info == null || !sawRinging) return null
    val missed = info.callStatus == CallStatus.MISSED || info.callStatus == CallStatus.CLOSED
    val kind = novaCallEndKind(
        NovaCallEndFacts(
            isGroup = info.isGroup(),
            // An incoming call that left the list connected was answered (here or elsewhere): not an end screen.
            wasConnected = false,
            isOwnOutgoing = false,
            declinedByCallee = false,
            ownHangUpBeforeAnswer = false,
            answeredElsewhere = info.answeredElsewhere,
            missedIncoming = missed && info.establishedTime == null,
        )
    ) ?: return null
    return NovaCallEndState(kind = kind, endedAt = now, selfUserId = selfUserId)
}

/**
 * Ongoing screen: the active call went away. Only a connected 1:1 call gets an end screen here;
 * [sawCall] is false when the screen never saw the call active.
 */
fun novaCallEndForOngoing(
    info: NovaCallEndInfo?,
    sawCall: Boolean,
    selfUserId: UserId,
    now: Instant,
): NovaCallEndState? {
    if (info == null || !sawCall) return null
    val kind = novaCallEndKind(
        NovaCallEndFacts(
            isGroup = info.isGroup(),
            wasConnected = info.establishedTime != null,
            isOwnOutgoing = false,
            declinedByCallee = false,
            ownHangUpBeforeAnswer = false,
            answeredElsewhere = info.answeredElsewhere,
            missedIncoming = false,
        )
    ) ?: return null
    return NovaCallEndState(kind = kind, endedAt = now, selfUserId = selfUserId, durationMs = info.durationUntil(now, kind))
}

private fun NovaCallEndInfo.durationUntil(now: Instant, kind: NovaCallEndKind): Long? =
    establishedTime?.takeIf { kind == NovaCallEndKind.Ended }?.let { (now - it).inWholeMilliseconds.coerceAtLeast(0L) }
