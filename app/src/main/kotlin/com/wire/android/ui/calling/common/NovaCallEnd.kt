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
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.NovaCallEndInfo
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Instant

/** The four Nova end screens (iOS NovaCallEndedViewController). */
enum class NovaCallEndKind {
    /** A connected 1:1 call ended by either side. Status "Call ended · mm:ss". */
    Ended,

    /** The callee declined the own outgoing 1:1 call with the Nova decline signal. */
    Declined,

    /** The own outgoing 1:1 call timed out unanswered (AVS timeout), without a local end. */
    NoAnswer,

    /** An incoming 1:1 call rang here and Wire stores it as missed (no local end). Stays until a tap. */
    Missed,
}

/** Everything the end screen decision looks at. Pure data, so the rule is testable without a call. */
data class NovaCallEndFacts(
    val isGroup: Boolean,
    val wasConnected: Boolean,
    val isOwnOutgoing: Boolean,
    val declinedByCallee: Boolean,
    /** This client ended or rejected the attempt (any hang-up path: screen, notification, Telecom, service). */
    val localEnd: Boolean,
    val answeredElsewhere: Boolean,
    /** Incoming only: the call rang while this screen watched it. */
    val rangHere: Boolean,
    /** AVS ended the attempt with TIMEOUT / TIMEOUT_ECONN. */
    val remoteTimeout: Boolean,
    /**
     * Wire's own missed-call decision for this close (the one that stores the missed-call entry, OnCloseCall):
     * remote cancel, timeout or a normal close of a call that rang unanswered; never a decline here or an answer.
     */
    val storedAsMissed: Boolean,
)

/**
 * Which end screen to show, or null to close the call screen right away as before.
 * Only positive causes open a screen: an unknown, normal or technical end of an unanswered call closes silently.
 */
fun novaCallEndKind(facts: NovaCallEndFacts): NovaCallEndKind? = when {
    facts.isGroup -> null
    facts.answeredElsewhere -> null
    facts.wasConnected -> NovaCallEndKind.Ended
    facts.localEnd -> null
    facts.isOwnOutgoing && facts.declinedByCallee -> NovaCallEndKind.Declined
    facts.isOwnOutgoing && facts.remoteTimeout -> NovaCallEndKind.NoAnswer
    facts.isOwnOutgoing -> null
    facts.rangHere && facts.storedAsMissed -> NovaCallEndKind.Missed
    else -> null
}

/**
 * A shown end screen. [durationMs] is set for [NovaCallEndKind.Ended] (first established until the recorded end),
 * [endedAt] is the recorded end of the attempt, else the moment the screen classified it (time of day for
 * [NovaCallEndKind.Missed]).
 * [selfUserId] is the account that opens the conversation or calls back; [attemptId] the call attempt shown.
 */
data class NovaCallEndState(
    val kind: NovaCallEndKind,
    val endedAt: Instant,
    val selfUserId: UserId,
    val durationMs: Long? = null,
    val attemptId: String? = null,
    /** Another own client answered or declined this call after it was shown: the screen closes without content. */
    val withdrawn: Boolean = false,
)

/** Ended, declined and no answer close by themselves 2.5 s after they became visible. */
const val NOVA_CALL_END_AUTO_CLOSE_MS = 2_500L

/** After the own hang-up of a connected 1:1 call the ongoing screen waits this long for the close, then finishes. */
const val NOVA_CALL_END_HANG_UP_FALLBACK_MS = 3_000L

/**
 * The ongoing hang-up safety net only finishes for the call it was started for ([hungUpGeneration]) and only from
 * the active content; a newer call in the conversation ([currentGeneration]) cancels it.
 */
fun novaCallEndHangUpFallbackApplies(hungUpGeneration: Int, currentGeneration: Int, active: Boolean): Boolean =
    active && hungUpGeneration == currentGeneration

/** Step of the visible-time countdown; the remaining time is kept between steps. */
const val NOVA_CALL_END_TICK_MS = 100L

fun novaCallEndAutoCloses(kind: NovaCallEndKind): Boolean = kind != NovaCallEndKind.Missed

/**
 * Counts the visible time down and closes at zero; returns at once for a missed call, which stays until a tap.
 * The caller starts it from the first visible frame and runs it only while the screen is resumed;
 * [remainingMs]/[setRemainingMs] keep the rest across pauses and activity recreation, so the 2.5 s are visible time
 * and never start again. Time is measured with the monotonic [nowMs]; when the run is cancelled (pause) the time
 * really elapsed since the last step is booked too. While [isPaused] is true (the Call back microphone prompt is
 * open) no time is counted.
 */
suspend fun novaCallEndAutoClose(
    kind: NovaCallEndKind,
    remainingMs: () -> Long,
    setRemainingMs: (Long) -> Unit,
    nowMs: () -> Long,
    isPaused: () -> Boolean = { false },
    onClose: () -> Unit,
) {
    if (!novaCallEndAutoCloses(kind)) return
    var last = nowMs()
    fun book() {
        val now = nowMs()
        val elapsed = (now - last).coerceAtLeast(0L)
        last = now
        if (!isPaused()) setRemainingMs((remainingMs() - elapsed).coerceAtLeast(0L))
    }
    try {
        while (remainingMs() > 0L) {
            delay(minOf(NOVA_CALL_END_TICK_MS, remainingMs()))
            book()
        }
    } finally {
        // Cancelled by a pause: the partial step still counts. After a normal end this books nothing (0 ms).
        book()
    }
    onClose()
}

/** What the end screen does on a locked device. */
enum class NovaCallEndLockAction { Show, CloseAtOnce }

/**
 * Privacy over the lock screen: no name, photo or actions while the device is locked. Every end screen then
 * closes at once (a missed call keeps its system notification). Unlocked, it shows as usual.
 */
fun novaCallEndLockAction(deviceLocked: Boolean): NovaCallEndLockAction =
    if (deviceLocked) NovaCallEndLockAction.CloseAtOnce else NovaCallEndLockAction.Show

/** Re-check on resume: a screen that once had to close for the lock stays closed, even after an unlock. */
fun novaCallEndLockStays(current: NovaCallEndLockAction, deviceLocked: Boolean): NovaCallEndLockAction =
    if (current == NovaCallEndLockAction.CloseAtOnce) current else novaCallEndLockAction(deviceLocked)

/**
 * A shown missed screen and a newer snapshot of the same attempt: true when another own client has since answered or
 * declined it, so the screen must close.
 */
fun novaCallEndWithdrawn(shown: NovaCallEndState, latest: NovaCallEndInfo?): Boolean =
    shown.kind == NovaCallEndKind.Missed && latest != null && latest.attemptId == shown.attemptId && latest.answeredElsewhere

/** What a new call in the same conversation does to a shown end screen. */
enum class NovaCallEndNewCall {
    /** A joined call (answered, established, still ongoing): this screen shows it again. */
    ShowCall,

    /** A ringing or starting call: the end screen closes; that call has its own starting screen. */
    Close,
}

fun novaCallEndOnNewCall(status: CallStatus): NovaCallEndNewCall = when (status) {
    CallStatus.ANSWERED, CallStatus.ESTABLISHED, CallStatus.STILL_ONGOING -> NovaCallEndNewCall.ShowCall
    else -> NovaCallEndNewCall.Close
}

private const val SECONDS_PER_MINUTE = 60L
private const val MILLIS_PER_SECOND = 1_000L

/** "01:23"; total minutes past an hour, e.g. "75:03". Negative input counts as zero. */
fun novaCallEndDuration(durationMs: Long): String {
    val total = durationMs.coerceAtLeast(0L) / MILLIS_PER_SECOND
    return String.format(Locale.ROOT, "%02d:%02d", total / SECONDS_PER_MINUTE, total % SECONDS_PER_MINUTE)
}

/** Local time of day, always 24 h "HH:mm" (iOS "Missed call · 14:05"). */
fun novaCallEndTimeOfDay(at: Instant, timeZone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("HH:mm", Locale.ROOT).apply { this.timeZone = timeZone }.format(Date(at.toEpochMilliseconds()))

private fun NovaCallEndInfo.isGroup(): Boolean = conversationType != Conversation.Type.OneOnOne

private fun NovaCallEndInfo.facts(isOwnOutgoing: Boolean, extraLocalEnd: Boolean, rangHere: Boolean, connected: Boolean) =
    NovaCallEndFacts(
        isGroup = isGroup(),
        wasConnected = connected,
        isOwnOutgoing = isOwnOutgoing,
        declinedByCallee = declinedByCallee,
        localEnd = localEnd || extraLocalEnd,
        answeredElsewhere = answeredElsewhere,
        rangHere = rangHere,
        remoteTimeout = endCause == NovaCallEndCause.TIMEOUT,
        // Own reject and a decline/answer elsewhere are never missed, whatever the stored decision says.
        storedAsMissed = storedAsMissed && endCause != NovaCallEndCause.REJECTED &&
            endCause != NovaCallEndCause.DECLINED_BY_CALLEE && endCause != NovaCallEndCause.ANSWERED_ELSEWHERE,
    )

/**
 * Outgoing screen: the own call closed. [selfHungUp] is the hang-up on this screen; any other local end
 * (notification, Telecom, service) comes from kalium. Unknown metadata closes as before.
 */
fun novaCallEndForOutgoing(
    info: NovaCallEndInfo?,
    selfHungUp: Boolean,
    selfUserId: UserId,
    now: Instant,
): NovaCallEndState? {
    if (info == null) return null
    val connected = info.establishedTime != null
    val kind = novaCallEndKind(info.facts(isOwnOutgoing = true, extraLocalEnd = selfHungUp, rangHere = false, connected = connected))
        ?: return null
    return info.toState(kind, selfUserId, now)
}

/**
 * Incoming screen: the ringing call left the incoming list without Accept or Decline on this screen.
 * [sawRinging] is false when the screen never saw this call ring (opened for a call that was already gone).
 * Missed exactly when Wire stores the close as missed and this device neither ended nor declined it.
 */
fun novaCallEndForIncoming(
    info: NovaCallEndInfo?,
    sawRinging: Boolean,
    selfUserId: UserId,
    now: Instant,
): NovaCallEndState? {
    if (info == null) return null
    // An incoming call that left the list connected was answered (here or elsewhere): not an end screen.
    if (info.establishedTime != null || info.callStatus in answeredStatuses) return null
    val kind = novaCallEndKind(info.facts(isOwnOutgoing = false, extraLocalEnd = false, rangHere = sawRinging, connected = false))
        ?: return null
    return info.toState(kind, selfUserId, now)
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
    if (info == null || !sawCall || info.establishedTime == null) return null
    val kind = novaCallEndKind(info.facts(isOwnOutgoing = false, extraLocalEnd = false, rangHere = false, connected = true))
        ?: return null
    return info.toState(kind, selfUserId, now)
}

private val answeredStatuses = setOf(CallStatus.ANSWERED, CallStatus.ESTABLISHED, CallStatus.STILL_ONGOING)

private fun NovaCallEndInfo.toState(kind: NovaCallEndKind, selfUserId: UserId, now: Instant) = NovaCallEndState(
    kind = kind,
    // The recorded end of this attempt (time of day of a missed call); the moment of classification if none.
    endedAt = endedTime ?: now,
    selfUserId = selfUserId,
    // From the first established time to the recorded end (the screen may notice it a little later).
    durationMs = establishedTime?.takeIf { kind == NovaCallEndKind.Ended }
        ?.let { ((endedTime ?: now) - it).inWholeMilliseconds.coerceAtLeast(0L) },
    attemptId = attemptId,
)
