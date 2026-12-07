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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import java.util.TimeZone
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class NovaCallEndTest {

    // --- decision rule -------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisionCases")
    fun `the end screen rule picks the iOS screen`(case: DecisionCase) {
        assertEquals(case.expected, novaCallEndKind(case.facts))
    }

    @Test
    fun `every combination of the nine facts respects the invariants`() {
        allFacts().forEach { facts ->
            val kind = novaCallEndKind(facts)
            if (facts.isGroup || facts.answeredElsewhere) assertNull(kind, facts.toString())
            if (facts.localEnd && !facts.wasConnected) assertNull(kind, facts.toString())
            when (kind) {
                NovaCallEndKind.Missed -> assertTrue(
                    !facts.isOwnOutgoing && !facts.wasConnected && facts.rangHere && facts.storedAsMissed && !facts.localEnd,
                    facts.toString(),
                )
                NovaCallEndKind.NoAnswer ->
                    assertTrue(facts.isOwnOutgoing && facts.remoteTimeout && !facts.declinedByCallee, facts.toString())
                NovaCallEndKind.Declined -> assertTrue(facts.isOwnOutgoing && facts.declinedByCallee, facts.toString())
                NovaCallEndKind.Ended -> assertTrue(facts.wasConnected, facts.toString())
                null -> Unit
            }
        }
    }

    // --- per screen mapping: real end causes ----------------------------------------------------------------

    @Test
    fun `outgoing declined by the callee shows declined without duration`() {
        val end = novaCallEndForOutgoing(info(cause = NovaCallEndCause.DECLINED_BY_CALLEE), false, self, now)

        assertEquals(NovaCallEndState(NovaCallEndKind.Declined, endedAt = now, selfUserId = self, attemptId = ATTEMPT), end)
    }

    @Test
    fun `outgoing AVS timeout without a local end shows no answer`() {
        assertEquals(NovaCallEndKind.NoAnswer, novaCallEndForOutgoing(info(cause = NovaCallEndCause.TIMEOUT), false, self, now)?.kind)
    }

    @Test
    fun `outgoing local end before the answer shows nothing, from this screen or from anywhere else`() {
        // Hang-up on this screen.
        assertNull(novaCallEndForOutgoing(info(cause = NovaCallEndCause.TIMEOUT), true, self, now))
        // Hang-up via notification, Telecom or service: kalium recorded the local end first.
        assertNull(novaCallEndForOutgoing(info(cause = NovaCallEndCause.LOCAL, localEnd = true), false, self, now))
        // Even if AVS later reports a timeout for it.
        assertNull(novaCallEndForOutgoing(info(cause = NovaCallEndCause.TIMEOUT, localEnd = true), false, self, now))
    }

    @ParameterizedTest
    @EnumSource(value = NovaCallEndCause::class, names = ["ERROR", "NORMAL", "REJECTED", "CANCELLED"])
    fun `outgoing technical error or another unanswered end shows nothing`(cause: NovaCallEndCause) {
        assertNull(novaCallEndForOutgoing(info(cause = cause), false, self, now))
    }

    @Test
    fun `outgoing without a recorded cause or without metadata shows nothing`() {
        assertNull(novaCallEndForOutgoing(info(cause = null), false, self, now))
        assertNull(novaCallEndForOutgoing(null, false, self, now))
    }

    @Test
    fun `outgoing that connected shows ended with the duration until the recorded end`() {
        val end = novaCallEndForOutgoing(
            info(
                cause = NovaCallEndCause.NORMAL,
                establishedTime = Instant.fromEpochMilliseconds(NOW_MS - 90_000),
                endedTime = Instant.fromEpochMilliseconds(NOW_MS - 7_000),
            ),
            false,
            self,
            now,
        )

        assertEquals(NovaCallEndKind.Ended, end?.kind)
        assertEquals(83_000L, end?.durationMs)
    }

    @ParameterizedTest
    @EnumSource(value = NovaCallEndCause::class, names = ["CANCELLED", "TIMEOUT", "NORMAL"])
    fun `incoming that Wire stores as missed after ringing here shows missed, also for a normal close`(cause: NovaCallEndCause) {
        val end = novaCallEndForIncoming(
            info(status = CallStatus.MISSED, cause = cause, storedAsMissed = true),
            sawRinging = true,
            selfUserId = self,
            now = now,
        )

        assertEquals(NovaCallEndState(NovaCallEndKind.Missed, endedAt = now, selfUserId = self, attemptId = ATTEMPT), end)
    }

    @Test
    fun `incoming after a local end is never missed`() {
        // e.g. endCall while accepting another call, or a decline from the notification before the caller cancelled
        assertNull(
            novaCallEndForIncoming(
                info(status = CallStatus.CLOSED, cause = NovaCallEndCause.LOCAL, localEnd = true, storedAsMissed = true),
                sawRinging = true,
                selfUserId = self,
                now = now,
            )
        )
        assertNull(
            novaCallEndForIncoming(
                info(status = CallStatus.REJECTED, cause = NovaCallEndCause.CANCELLED, localEnd = true, storedAsMissed = true),
                sawRinging = true,
                selfUserId = self,
                now = now,
            )
        )
    }

    @ParameterizedTest
    @EnumSource(value = NovaCallEndCause::class, names = ["ERROR", "NORMAL", "CANCELLED", "TIMEOUT"])
    fun `incoming that Wire does not store as missed shows nothing`(cause: NovaCallEndCause) {
        assertNull(novaCallEndForIncoming(info(status = CallStatus.CLOSED, cause = cause, storedAsMissed = false), true, self, now))
    }

    @ParameterizedTest
    @EnumSource(value = NovaCallEndCause::class, names = ["REJECTED", "DECLINED_BY_CALLEE", "ANSWERED_ELSEWHERE"])
    fun `incoming own reject, decline or answer elsewhere is never missed even if stored so`(cause: NovaCallEndCause) {
        assertNull(novaCallEndForIncoming(info(status = CallStatus.CLOSED, cause = cause, storedAsMissed = true), true, self, now))
    }

    @Test
    fun `incoming that never rang here, was answered or is a group shows nothing`() {
        val stored = NovaCallEndCause.CANCELLED
        assertNull(novaCallEndForIncoming(info(status = CallStatus.MISSED, cause = stored, storedAsMissed = true), false, self, now))
        assertNull(novaCallEndForIncoming(info(status = CallStatus.ANSWERED, cause = stored, storedAsMissed = true), true, self, now))
        assertNull(
            novaCallEndForIncoming(
                info(status = CallStatus.MISSED, cause = stored, storedAsMissed = true, type = Conversation.Type.Group.Regular),
                true,
                self,
                now,
            )
        )
    }

    @Test
    fun `ongoing connected 1to1 shows ended whoever ended it, unconnected or unseen or group shows nothing`() {
        val connected = info(
            cause = NovaCallEndCause.LOCAL,
            localEnd = true,
            establishedTime = Instant.fromEpochMilliseconds(NOW_MS - 5_000),
        )
        assertEquals(5_000L, novaCallEndForOngoing(connected, sawCall = true, selfUserId = self, now = now)?.durationMs)
        assertNull(novaCallEndForOngoing(connected, sawCall = false, selfUserId = self, now = now))
        assertNull(novaCallEndForOngoing(info(cause = NovaCallEndCause.NORMAL), sawCall = true, selfUserId = self, now = now))
        assertNull(
            novaCallEndForOngoing(
                info(establishedTime = Instant.fromEpochMilliseconds(0), type = Conversation.Type.Group.Regular),
                sawCall = true,
                selfUserId = self,
                now = now,
            )
        )
    }

    @Test
    fun `a missed call shows the recorded end time, the classification time only without one`() {
        val recorded = Instant.fromEpochMilliseconds(NOW_MS - 75_000)
        val withEnd = novaCallEndForIncoming(
            info(status = CallStatus.MISSED, cause = NovaCallEndCause.CANCELLED, storedAsMissed = true, endedTime = recorded),
            sawRinging = true,
            selfUserId = self,
            now = now,
        )
        val withoutEnd = novaCallEndForIncoming(
            info(status = CallStatus.MISSED, cause = NovaCallEndCause.CANCELLED, storedAsMissed = true),
            sawRinging = true,
            selfUserId = self,
            now = now,
        )

        assertEquals(recorded, withEnd?.endedAt)
        assertEquals(now, withoutEnd?.endedAt)
    }

    @Test
    fun `a shown missed screen is withdrawn only when its own attempt was handled elsewhere`() {
        val shown = NovaCallEndState(NovaCallEndKind.Missed, endedAt = now, selfUserId = self, attemptId = ATTEMPT)
        val handled = info(status = CallStatus.MISSED, cause = NovaCallEndCause.CANCELLED, storedAsMissed = true)
            .copy(answeredElsewhere = true)

        assertTrue(novaCallEndWithdrawn(shown, handled))
        assertFalse(novaCallEndWithdrawn(shown, handled.copy(attemptId = "newer-attempt")))
        assertFalse(novaCallEndWithdrawn(shown, handled.copy(answeredElsewhere = false)))
        assertFalse(novaCallEndWithdrawn(shown, null))
        assertFalse(novaCallEndWithdrawn(shown.copy(kind = NovaCallEndKind.Ended), handled))
    }

    // --- lock screen and new call -------------------------------------------------------------------------

    @Test
    fun `on a locked device the end screen closes at once, unlocked it shows`() {
        assertEquals(NovaCallEndLockAction.CloseAtOnce, novaCallEndLockAction(deviceLocked = true))
        assertEquals(NovaCallEndLockAction.Show, novaCallEndLockAction(deviceLocked = false))
    }

    @Test
    fun `a new call replaces the end screen, a joined call shows again and a ringing one closes it`() {
        listOf(CallStatus.ANSWERED, CallStatus.ESTABLISHED, CallStatus.STILL_ONGOING).forEach {
            assertEquals(NovaCallEndNewCall.ShowCall, novaCallEndOnNewCall(it), it.name)
        }
        listOf(CallStatus.INCOMING, CallStatus.STARTED).forEach {
            assertEquals(NovaCallEndNewCall.Close, novaCallEndOnNewCall(it), it.name)
        }
    }

    // --- 36 dp circle-to-name gap (end screen only) -------------------------------------------------------

    @Test
    fun `the default gap stays 24 dp, the end screen gap is 36 dp`() {
        assertEquals(24f, NOVA_HALO_CIRCLE_TO_NAME_DP)
        assertEquals(36f, NOVA_HALO_END_CIRCLE_TO_NAME_DP)
        val args = Triple(393f, 852f, 600f)
        val implicit = novaHaloPlaceCircle(
            args.first, args.second, false, textBelowCircleDp = 90f, cardTopDp = args.third, topLimitDp = 72f,
        )
        val explicit = novaHaloPlaceCircle(
            args.first, args.second, false, textBelowCircleDp = 90f, cardTopDp = args.third, topLimitDp = 72f,
            circleToNameDp = NOVA_HALO_CIRCLE_TO_NAME_DP,
        )
        assertEquals(implicit, explicit)
        assertEquals(
            novaHaloCardViewportDp(852f, 24f, 48f, 50f, 1f),
            novaHaloCardViewportDp(852f, 24f, 48f, 50f, 1f, circleToNameDp = NOVA_HALO_CIRCLE_TO_NAME_DP),
        )
        assertEquals(
            novaHaloCardViewportDp(852f, 24f, 48f, 50f, 1f) - 12f,
            novaHaloCardViewportDp(852f, 24f, 48f, 50f, 1f, circleToNameDp = NOVA_HALO_END_CIRCLE_TO_NAME_DP),
            0.01f,
        )
    }

    @ParameterizedTest(name = "{0} x {1}")
    @MethodSource("endScreenSizes")
    fun `with the 36 dp gap the status still ends at least 16 dp above the card`(width: Float, height: Float, cardTop: Float) {
        val text = 90f
        val placed = novaHaloPlaceCircle(
            viewWidthDp = width,
            viewHeightDp = height,
            wide = width >= 600f,
            textBelowCircleDp = text,
            cardTopDp = cardTop,
            topLimitDp = 72f,
            circleToNameDp = NOVA_HALO_END_CIRCLE_TO_NAME_DP,
        )
        val nameTop = placed.centerYDp + placed.diameterDp / 2f + NOVA_HALO_END_CIRCLE_TO_NAME_DP
        val shownText = minOf(text, placed.textLimitDp)
        assertTrue(placed.statusToCardDp + 0.01f >= NOVA_HALO_STATUS_TO_CARD_DP)
        assertTrue(nameTop + shownText <= cardTop - NOVA_HALO_STATUS_TO_CARD_DP + 0.05f, "$width x $height: $placed")
        assertTrue(placed.diameterDp == 0f || placed.diameterDp + 0.01f >= NOVA_HALO_CIRCLE_MIN_DP)
    }

    @Test
    fun `once closed for the lock the end screen stays closed after an unlock, a later lock closes it`() {
        assertEquals(NovaCallEndLockAction.CloseAtOnce, novaCallEndLockStays(NovaCallEndLockAction.CloseAtOnce, deviceLocked = false))
        assertEquals(NovaCallEndLockAction.CloseAtOnce, novaCallEndLockStays(NovaCallEndLockAction.Show, deviceLocked = true))
        assertEquals(NovaCallEndLockAction.Show, novaCallEndLockStays(NovaCallEndLockAction.Show, deviceLocked = false))
    }

    @Test
    fun `the hang-up safety net only finishes for its own call and from the active content`() {
        assertTrue(novaCallEndHangUpFallbackApplies(hungUpGeneration = 1, currentGeneration = 1, active = true))
        assertFalse(novaCallEndHangUpFallbackApplies(hungUpGeneration = 1, currentGeneration = 2, active = true))
        assertFalse(novaCallEndHangUpFallbackApplies(hungUpGeneration = 1, currentGeneration = 1, active = false))
    }

    // --- formats -------------------------------------------------------------------------------------------

    @Test
    fun `duration is mm ss with total minutes`() {
        assertEquals("00:00", novaCallEndDuration(0))
        assertEquals("00:00", novaCallEndDuration(-5_000))
        assertEquals("00:09", novaCallEndDuration(9_999))
        assertEquals("01:23", novaCallEndDuration(83_000))
        assertEquals("59:59", novaCallEndDuration(3_599_000))
        assertEquals("60:00", novaCallEndDuration(3_600_000))
        assertEquals("75:03", novaCallEndDuration(4_503_000))
    }

    @Test
    fun `missed time is local 24 h HH mm`() {
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        // 2026-12-07 13:05 UTC = 14:05 in Berlin (winter time)
        val at = Instant.parse("2026-12-07T13:05:00Z")
        assertEquals("14:05", novaCallEndTimeOfDay(at, berlin))
        assertEquals("23:59", novaCallEndTimeOfDay(Instant.parse("2026-12-07T22:59:00Z"), berlin))
        assertEquals("13:05", novaCallEndTimeOfDay(at, TimeZone.getTimeZone("UTC")))
    }

    // --- 2.5 s visible-time auto close ----------------------------------------------------------------------

    @Test
    fun `ended, declined and no answer close after exactly 2_5 s`() = runTest {
        listOf(NovaCallEndKind.Ended, NovaCallEndKind.Declined, NovaCallEndKind.NoAnswer).forEach { kind ->
            var closed = 0
            var remaining = NOVA_CALL_END_AUTO_CLOSE_MS
            launch { novaCallEndAutoClose(kind, { remaining }, { remaining = it }, nowMs = { currentTime }) { closed++ } }

            advanceTimeBy(NOVA_CALL_END_AUTO_CLOSE_MS - 1)
            runCurrent()
            assertEquals(0, closed, "$kind closed too early")

            advanceTimeBy(1)
            runCurrent()
            assertEquals(1, closed, "$kind did not close at 2.5 s")
        }
    }

    @Test
    fun `a pause keeps the remaining time and the countdown never restarts`() = runTest {
        var remaining = NOVA_CALL_END_AUTO_CLOSE_MS
        var closed = 0
        // Visible for 1 s, then paused (job cancelled, as repeatOnLifecycle does).
        val first = launch {
            novaCallEndAutoClose(NovaCallEndKind.Ended, { remaining }, { remaining = it }, nowMs = { currentTime }) { closed++ }
        }
        advanceTimeBy(1_000)
        runCurrent()
        first.cancel()
        assertEquals(1_500L, remaining)

        // Long pause: no time passes on the screen.
        advanceTimeBy(60_000)
        assertEquals(1_500L, remaining)
        assertEquals(0, closed)

        // Resumed (or recreated with the saved rest): closes after the remaining 1.5 s only.
        launch { novaCallEndAutoClose(NovaCallEndKind.Ended, { remaining }, { remaining = it }, nowMs = { currentTime }) { closed++ } }
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(0, closed)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, closed)
    }

    @Test
    fun `a pause in the middle of a step books the time really elapsed`() = runTest {
        var remaining = NOVA_CALL_END_AUTO_CLOSE_MS
        val job = launch {
            novaCallEndAutoClose(NovaCallEndKind.Ended, { remaining }, { remaining = it }, nowMs = { currentTime }) { }
        }
        advanceTimeBy(1_050)
        runCurrent()
        job.cancel()
        runCurrent()

        // 10 full steps (1000 ms) plus the 50 ms of the interrupted one.
        assertEquals(1_450L, remaining)
    }

    @Test
    fun `the countdown pauses while the Call back permission prompt is open`() = runTest {
        var remaining = NOVA_CALL_END_AUTO_CLOSE_MS
        var paused = false
        var closed = 0
        launch {
            novaCallEndAutoClose(
                NovaCallEndKind.Ended, { remaining }, { remaining = it }, nowMs = { currentTime }, isPaused = { paused },
            ) { closed++ }
        }
        advanceTimeBy(1_000)
        runCurrent()
        paused = true
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(0, closed)
        assertEquals(1_500L, remaining)

        paused = false
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(1, closed)
    }

    @Test
    fun `missed never closes by itself`() = runTest {
        var closed = 0
        launch { novaCallEndAutoClose(NovaCallEndKind.Missed, { NOVA_CALL_END_AUTO_CLOSE_MS }, {}, nowMs = { currentTime }) { closed++ } }

        advanceTimeBy(60 * NOVA_CALL_END_AUTO_CLOSE_MS)
        runCurrent()

        assertEquals(0, closed)
        assertFalse(novaCallEndAutoCloses(NovaCallEndKind.Missed))
        assertEquals(2_500L, NOVA_CALL_END_AUTO_CLOSE_MS)
    }

    data class DecisionCase(val name: String, val facts: NovaCallEndFacts, val expected: NovaCallEndKind?) {
        override fun toString(): String = name
    }

    companion object {
        private const val NOW_MS = 1_000_000L
        private const val ATTEMPT = "attempt-1"
        private val now = Instant.fromEpochMilliseconds(NOW_MS)
        private val self = UserId("self", "domain")

        private val none = NovaCallEndFacts(
            isGroup = false,
            wasConnected = false,
            isOwnOutgoing = false,
            declinedByCallee = false,
            localEnd = false,
            answeredElsewhere = false,
            rangHere = false,
            remoteTimeout = false,
            storedAsMissed = false,
        )
        private val outgoing = none.copy(isOwnOutgoing = true)
        private val ringing = none.copy(rangHere = true)

        @JvmStatic
        fun endScreenSizes(): List<Arguments> = listOf(
            Arguments.of(360f, 640f, 440f),
            Arguments.of(393f, 852f, 620f),
            Arguments.of(440f, 956f, 720f),
            Arguments.of(820f, 1180f, 900f),
            // short window: the circle shrinks or is omitted, the 16 dp gap still wins
            Arguments.of(640f, 360f, 220f),
        )

        @JvmStatic
        fun decisionCases(): List<DecisionCase> = listOf(
            DecisionCase("connected 1:1 ended by the other side", none.copy(wasConnected = true), NovaCallEndKind.Ended),
            DecisionCase("connected 1:1 ended here", none.copy(wasConnected = true, localEnd = true), NovaCallEndKind.Ended),
            DecisionCase("connected own outgoing", outgoing.copy(wasConnected = true), NovaCallEndKind.Ended),
            DecisionCase("connected group call", none.copy(wasConnected = true, isGroup = true), null),
            DecisionCase("connected but answered elsewhere", none.copy(wasConnected = true, answeredElsewhere = true), null),
            DecisionCase("own outgoing declined by the callee", outgoing.copy(declinedByCallee = true), NovaCallEndKind.Declined),
            DecisionCase("own outgoing AVS timeout", outgoing.copy(remoteTimeout = true), NovaCallEndKind.NoAnswer),
            DecisionCase("own outgoing local end before the answer", outgoing.copy(localEnd = true), null),
            DecisionCase("own outgoing local end, then AVS timeout", outgoing.copy(localEnd = true, remoteTimeout = true), null),
            DecisionCase("own outgoing local end beats a late decline", outgoing.copy(localEnd = true, declinedByCallee = true), null),
            DecisionCase("own outgoing technical error or normal end", outgoing, null),
            DecisionCase("own outgoing group timeout", outgoing.copy(isGroup = true, remoteTimeout = true), null),
            DecisionCase("incoming rang here, Wire stores it as missed", ringing.copy(storedAsMissed = true), NovaCallEndKind.Missed),
            DecisionCase("incoming rang here, timed out but not stored as missed", ringing.copy(remoteTimeout = true), null),
            DecisionCase("incoming rang here, technical error", ringing, null),
            DecisionCase("incoming rang here, ended locally", ringing.copy(storedAsMissed = true, localEnd = true), null),
            DecisionCase("incoming never rang here", none.copy(storedAsMissed = true), null),
            DecisionCase("incoming group missed", ringing.copy(storedAsMissed = true, isGroup = true), null),
            DecisionCase("incoming answered elsewhere", ringing.copy(storedAsMissed = true, answeredElsewhere = true), null),
        )

        private fun allFacts(): List<NovaCallEndFacts> = (0 until (1 shl 9)).map { bits ->
            fun bit(i: Int) = (bits and (1 shl i)) != 0
            NovaCallEndFacts(
                isGroup = bit(0),
                wasConnected = bit(1),
                isOwnOutgoing = bit(2),
                declinedByCallee = bit(3),
                localEnd = bit(4),
                answeredElsewhere = bit(5),
                rangHere = bit(6),
                remoteTimeout = bit(7),
                storedAsMissed = bit(8),
            )
        }

        @Suppress("LongParameterList")
        private fun info(
            status: CallStatus = CallStatus.CLOSED,
            type: Conversation.Type = Conversation.Type.OneOnOne,
            establishedTime: Instant? = null,
            cause: NovaCallEndCause? = null,
            localEnd: Boolean = false,
            endedTime: Instant? = null,
            storedAsMissed: Boolean = false,
        ) = NovaCallEndInfo(
            attemptId = ATTEMPT,
            conversationType = type,
            callStatus = status,
            callerId = self,
            establishedTime = establishedTime,
            endCause = cause,
            localEnd = localEnd,
            endedTime = endedTime,
            answeredElsewhere = cause == NovaCallEndCause.ANSWERED_ELSEWHERE,
            storedAsMissed = storedAsMissed,
        )
    }
}
