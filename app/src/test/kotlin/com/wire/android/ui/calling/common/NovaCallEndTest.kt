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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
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
    fun `every combination of the seven facts maps to a screen or none, groups and answered elsewhere never`() {
        allFacts().forEach { facts ->
            val kind = novaCallEndKind(facts)
            if (facts.isGroup || facts.answeredElsewhere) assertNull(kind, facts.toString())
            if (kind == NovaCallEndKind.Missed) assertFalse(facts.isOwnOutgoing || facts.wasConnected, facts.toString())
            if (kind == NovaCallEndKind.Declined || kind == NovaCallEndKind.NoAnswer) {
                assertTrue(facts.isOwnOutgoing && !facts.ownHangUpBeforeAnswer && !facts.wasConnected, facts.toString())
            }
        }
    }

    // --- per screen mapping --------------------------------------------------------------------------------

    @Test
    fun `outgoing declined by the callee shows declined without duration`() {
        val end = novaCallEndForOutgoing(info(declinedByCallee = true), selfHungUp = false, selfUserId = self, now = now)

        assertEquals(NovaCallEndState(NovaCallEndKind.Declined, endedAt = now, selfUserId = self), end)
    }

    @Test
    fun `outgoing timeout shows no answer`() {
        assertEquals(
            NovaCallEndKind.NoAnswer,
            novaCallEndForOutgoing(info(), selfHungUp = false, selfUserId = self, now = now)?.kind,
        )
    }

    @Test
    fun `outgoing own hang-up before an answer shows nothing`() {
        assertNull(novaCallEndForOutgoing(info(), selfHungUp = true, selfUserId = self, now = now))
    }

    @Test
    fun `outgoing without call metadata shows nothing`() {
        assertNull(novaCallEndForOutgoing(null, selfHungUp = false, selfUserId = self, now = now))
    }

    @Test
    fun `outgoing that connected shows ended with the duration`() {
        val end = novaCallEndForOutgoing(
            info(establishedTime = Instant.fromEpochMilliseconds(NOW_MS - 83_000)),
            selfHungUp = false,
            selfUserId = self,
            now = now,
        )

        assertEquals(NovaCallEndKind.Ended, end?.kind)
        assertEquals(83_000L, end?.durationMs)
    }

    @Test
    fun `incoming missed shows missed with the end time`() {
        val end = novaCallEndForIncoming(info(status = CallStatus.MISSED), sawRinging = true, selfUserId = self, now = now)

        assertEquals(NovaCallEndState(NovaCallEndKind.Missed, endedAt = now, selfUserId = self), end)
    }

    @Test
    fun `incoming closed by the caller after ringing shows missed`() {
        assertEquals(
            NovaCallEndKind.Missed,
            novaCallEndForIncoming(info(status = CallStatus.CLOSED), sawRinging = true, selfUserId = self, now = now)?.kind,
        )
    }

    @Test
    fun `incoming that never rang on this screen, declined, answered or answered elsewhere shows nothing`() {
        assertNull(novaCallEndForIncoming(info(status = CallStatus.MISSED), sawRinging = false, selfUserId = self, now = now))
        assertNull(novaCallEndForIncoming(info(status = CallStatus.REJECTED), sawRinging = true, selfUserId = self, now = now))
        assertNull(novaCallEndForIncoming(info(status = CallStatus.ANSWERED), sawRinging = true, selfUserId = self, now = now))
        assertNull(novaCallEndForIncoming(info(status = CallStatus.ESTABLISHED), sawRinging = true, selfUserId = self, now = now))
        assertNull(
            novaCallEndForIncoming(
                info(status = CallStatus.CLOSED, answeredElsewhere = true),
                sawRinging = true,
                selfUserId = self,
                now = now,
            )
        )
    }

    @Test
    fun `incoming group call shows nothing`() {
        assertNull(
            novaCallEndForIncoming(
                info(status = CallStatus.MISSED, type = Conversation.Type.Group.Regular),
                sawRinging = true,
                selfUserId = self,
                now = now,
            )
        )
    }

    @Test
    fun `ongoing connected 1to1 shows ended, unconnected or unseen or group shows nothing`() {
        val connected = info(establishedTime = Instant.fromEpochMilliseconds(NOW_MS - 5_000))
        assertEquals(5_000L, novaCallEndForOngoing(connected, sawCall = true, selfUserId = self, now = now)?.durationMs)
        assertNull(novaCallEndForOngoing(connected, sawCall = false, selfUserId = self, now = now))
        assertNull(novaCallEndForOngoing(info(), sawCall = true, selfUserId = self, now = now))
        assertNull(
            novaCallEndForOngoing(
                info(establishedTime = Instant.fromEpochMilliseconds(0), type = Conversation.Type.Group.Regular),
                sawCall = true,
                selfUserId = self,
                now = now,
            )
        )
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

    // --- duration ------------------------------------------------------------------------------------------

    @Test
    fun `duration is mm ss and h mm ss from one hour`() {
        assertEquals("00:00", novaCallEndDuration(0))
        assertEquals("00:00", novaCallEndDuration(-5_000))
        assertEquals("00:09", novaCallEndDuration(9_999))
        assertEquals("01:23", novaCallEndDuration(83_000))
        assertEquals("59:59", novaCallEndDuration(3_599_000))
        assertEquals("1:00:00", novaCallEndDuration(3_600_000))
        assertEquals("1:02:03", novaCallEndDuration(3_723_000))
    }

    // --- 2.5 s auto close ----------------------------------------------------------------------------------

    @Test
    fun `ended, declined and no answer close after exactly 2_5 s`() = runTest {
        listOf(NovaCallEndKind.Ended, NovaCallEndKind.Declined, NovaCallEndKind.NoAnswer).forEach { kind ->
            var closed = 0
            launch { novaCallEndAutoClose(kind) { closed++ } }

            advanceTimeBy(NOVA_CALL_END_AUTO_CLOSE_MS - 1)
            runCurrent()
            assertEquals(0, closed, "$kind closed too early")

            advanceTimeBy(1)
            runCurrent()
            assertEquals(1, closed, "$kind did not close at 2.5 s")
        }
    }

    @Test
    fun `missed never closes by itself`() = runTest {
        var closed = 0
        launch { novaCallEndAutoClose(NovaCallEndKind.Missed) { closed++ } }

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
        private val now = Instant.fromEpochMilliseconds(NOW_MS)
        private val self = UserId("self", "domain")

        private val none = NovaCallEndFacts(
            isGroup = false,
            wasConnected = false,
            isOwnOutgoing = false,
            declinedByCallee = false,
            ownHangUpBeforeAnswer = false,
            answeredElsewhere = false,
            missedIncoming = false,
        )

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
            DecisionCase(
                "connected own outgoing 1:1 ended by either side",
                none.copy(wasConnected = true, isOwnOutgoing = true),
                NovaCallEndKind.Ended,
            ),
            DecisionCase("connected group call", none.copy(wasConnected = true, isGroup = true), null),
            DecisionCase("connected but answered elsewhere", none.copy(wasConnected = true, answeredElsewhere = true), null),
            DecisionCase(
                "own outgoing declined by the callee",
                none.copy(isOwnOutgoing = true, declinedByCallee = true),
                NovaCallEndKind.Declined,
            ),
            DecisionCase("own outgoing timed out", none.copy(isOwnOutgoing = true), NovaCallEndKind.NoAnswer),
            DecisionCase("own hang-up before an answer", none.copy(isOwnOutgoing = true, ownHangUpBeforeAnswer = true), null),
            DecisionCase(
                "own hang-up before an answer wins over a late decline",
                none.copy(isOwnOutgoing = true, ownHangUpBeforeAnswer = true, declinedByCallee = true),
                null,
            ),
            DecisionCase("own outgoing group call not answered", none.copy(isOwnOutgoing = true, isGroup = true), null),
            DecisionCase(
                "own outgoing group call declined",
                none.copy(isOwnOutgoing = true, isGroup = true, declinedByCallee = true),
                null,
            ),
            DecisionCase("incoming 1:1 missed", none.copy(missedIncoming = true), NovaCallEndKind.Missed),
            DecisionCase("incoming group missed", none.copy(missedIncoming = true, isGroup = true), null),
            DecisionCase("incoming answered elsewhere", none.copy(missedIncoming = true, answeredElsewhere = true), null),
            DecisionCase("incoming declined or answered here (not missed)", none, null),
        )

        private fun allFacts(): List<NovaCallEndFacts> = (0 until (1 shl 7)).map { bits ->
            fun bit(i: Int) = (bits and (1 shl i)) != 0
            NovaCallEndFacts(
                isGroup = bit(0),
                wasConnected = bit(1),
                isOwnOutgoing = bit(2),
                declinedByCallee = bit(3),
                ownHangUpBeforeAnswer = bit(4),
                answeredElsewhere = bit(5),
                missedIncoming = bit(6),
            )
        }

        private fun info(
            status: CallStatus = CallStatus.CLOSED,
            type: Conversation.Type = Conversation.Type.OneOnOne,
            establishedTime: Instant? = null,
            answeredElsewhere: Boolean = false,
            declinedByCallee: Boolean = false,
        ) = NovaCallEndInfo(
            conversationType = type,
            callStatus = status,
            callerId = self,
            establishedTime = establishedTime,
            answeredElsewhere = answeredElsewhere,
            declinedByCallee = declinedByCallee,
        )
    }
}
