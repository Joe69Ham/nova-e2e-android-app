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
package com.wire.android.services

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class FcmHighPriorityStatsTest {

    @Test
    fun `given high wake when a notification arrives inside the window then it counts as with notification`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(FcmHighPriorityStats.WINDOW_MS)
        stats.onVisibleNotification()

        assertEquals(1L, stats.snapshot().high)
        assertEquals(1L, stats.snapshot().withNotification)
        assertEquals(0L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given high wake when the window has elapsed then a late notification counts as without`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(FcmHighPriorityStats.WINDOW_MS + 1)
        stats.onVisibleNotification()

        assertEquals(1L, stats.snapshot().high)
        assertEquals(0L, stats.snapshot().withNotification)
        assertEquals(1L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given two high wakes when one notification arrives inside both windows then both count as with`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(1_000)
        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        stats.onVisibleNotification()

        assertEquals(2L, stats.snapshot().high)
        assertEquals(2L, stats.snapshot().withNotification)
        assertEquals(0L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given one high wake when several notifications arrive then it counts only once`() {
        val stats = stats(FakeClock())

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        repeat(3) { stats.onVisibleNotification() }

        assertEquals(1L, stats.snapshot().withNotification)
        assertEquals(0L, stats.snapshot().withoutNotification)
        assertEquals(1L, stats.snapshot().high)
    }

    @Test
    fun `given an open high wake when a new instance loads the same store then it counts as without`() {
        val store = MemoryStore()
        val clock = FcmMonotonicClock { 0L }
        FcmHighPriorityStats(clock = clock, store = store, log = {}).onWakeSignal(FcmOriginalPriority.HIGH)

        val reloaded = FcmHighPriorityStats(clock = clock, store = store, log = {})
        reloaded.onVisibleNotification()

        assertEquals(1L, reloaded.snapshot().high)
        assertEquals(0L, reloaded.snapshot().withNotification)
        assertEquals(1L, reloaded.snapshot().withoutNotification)
    }

    @Test
    fun `given normal wakes when counting then they stay separate from high`() {
        val stats = stats(FakeClock())

        stats.onWakeSignal(FcmOriginalPriority.NORMAL)
        stats.onWakeSignal(FcmOriginalPriority.NORMAL)
        stats.onWakeSignal(FcmOriginalPriority.HIGH)

        val counters = stats.snapshot()
        assertEquals(2L, counters.normal)
        assertEquals(1L, counters.high)
        assertEquals(0L, counters.withNotification)
        assertEquals(0L, counters.withoutNotification)
    }

    @Test
    fun `given high wakes when the 20th arrives then one log line carries only the counters`() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val stats = stats(clock, lines::add)

        stats.onWakeSignal(FcmOriginalPriority.NORMAL)
        repeat((FcmHighPriorityStats.LOG_EVERY - 1).toInt()) {
            stats.onWakeSignal(FcmOriginalPriority.HIGH)
        }
        assertEquals(emptyList<String>(), lines)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)

        assertEquals("NovaFcmStats", FcmHighPriorityStats.LOG_TAG)
        assertEquals(
            listOf("high=20 with=0 without=0 normal=1 open=20 withoutPct=0"),
            lines,
        )

        repeat(FcmHighPriorityStats.LOG_EVERY.toInt()) {
            stats.onWakeSignal(FcmOriginalPriority.HIGH)
        }
        assertEquals(
            "high=40 with=0 without=0 normal=1 open=40 withoutPct=0",
            lines.last(),
        )
    }

    @Test
    fun `given the production clock when wiring stats then it is elapsed realtime`() {
        assertSame(ElapsedRealtimeClock, FcmHighPriorityStatsAccess.clock)
    }

    private fun stats(clock: FakeClock, log: (String) -> Unit = {}) =
        FcmHighPriorityStats(clock = clock, store = MemoryStore(), log = log)

    private class FakeClock(var now: Long = 0L) : FcmMonotonicClock {
        override fun now(): Long = now
        fun advance(ms: Long) {
            now += ms
        }
    }

    private class MemoryStore : FcmHighPriorityStatsStore {
        private var counters = FcmHighPriorityCounters()
        override fun read(): FcmHighPriorityCounters = counters
        override fun write(counters: FcmHighPriorityCounters) {
            this.counters = counters
        }
    }
}
