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

import android.app.NotificationManager
import android.content.Context
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

class FcmHighPriorityStatsTest {

    @AfterEach
    fun resetStatsAccess() {
        FcmHighPriorityStatsAccess.resetForTest()
    }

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
    fun `given two high wakes when one notification arrives then only the oldest counts as with`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(1_000)
        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        stats.onVisibleNotification()

        assertEquals(2L, stats.snapshot().high)
        assertEquals(1L, stats.snapshot().withNotification)
        assertEquals(0L, stats.snapshot().withoutNotification)

        stats.onVisibleNotification()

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
    fun `given an open high wake when a new instance loads the same boot then a notification counts as with`() {
        val store = MemoryStore()
        val clock = FakeClock()
        val boot = FcmBootCount { BOOT }

        FcmHighPriorityStats(clock = clock, store = store, bootCount = boot, log = {})
            .onWakeSignal(FcmOriginalPriority.HIGH)
        assertEquals(BOOT, store.read().bootCount)
        assertEquals(listOf(0L), store.read().openWakeElapsed)

        val reloaded = FcmHighPriorityStats(clock = clock, store = store, bootCount = boot, log = {})
        reloaded.onVisibleNotification()

        assertEquals(1L, reloaded.snapshot().high)
        assertEquals(1L, reloaded.snapshot().withNotification)
        assertEquals(0L, reloaded.snapshot().withoutNotification)
        assertEquals(emptyList<Long>(), store.read().openWakeElapsed)
    }

    @Test
    fun `given an open high wake when the boot count changes then it counts as without`() {
        val store = MemoryStore()
        val clock = FakeClock()
        var boot = BOOT
        FcmHighPriorityStats(clock = clock, store = store, bootCount = FcmBootCount { boot }, log = {})
            .onWakeSignal(FcmOriginalPriority.HIGH)

        boot = BOOT + 1
        val reloaded = FcmHighPriorityStats(clock = clock, store = store, bootCount = FcmBootCount { boot }, log = {})
        reloaded.onVisibleNotification()

        assertEquals(1L, reloaded.snapshot().high)
        assertEquals(0L, reloaded.snapshot().withNotification)
        assertEquals(1L, reloaded.snapshot().withoutNotification)
    }

    @Test
    fun `given an open high wake when a new instance loads after the window then it counts as without`() {
        val store = MemoryStore()
        val clock = FakeClock()
        val boot = FcmBootCount { BOOT }
        FcmHighPriorityStats(clock = clock, store = store, bootCount = boot, log = {})
            .onWakeSignal(FcmOriginalPriority.HIGH)

        clock.advance(FcmHighPriorityStats.WINDOW_MS + 1)
        val reloaded = FcmHighPriorityStats(clock = clock, store = store, bootCount = boot, log = {})

        assertEquals(1L, reloaded.snapshot().withoutNotification)
        assertEquals(0L, reloaded.snapshot().withNotification)
        assertEquals(emptyList<Long>(), store.read().openWakeElapsed)
    }

    @Test
    fun `given an open high wake when the window elapses before the next read then snapshot counts it as without`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(FcmHighPriorityStats.WINDOW_MS + 1)

        assertEquals(1L, stats.snapshot().withoutNotification)
        assertEquals(0L, stats.snapshot().withNotification)
    }

    @Test
    fun `given more open signals than the cap when another arrives then the oldest counts as without`() {
        val store = MemoryStore()
        val stats = FcmHighPriorityStats(clock = FakeClock(), store = store, bootCount = FcmBootCount { BOOT }, log = {})

        repeat(FcmHighPriorityStats.MAX_OPEN + 1) {
            stats.onWakeSignal(FcmOriginalPriority.HIGH)
        }

        assertEquals(FcmHighPriorityStats.MAX_OPEN, store.read().openWakeElapsed.size)
        assertEquals((FcmHighPriorityStats.MAX_OPEN + 1).toLong(), stats.snapshot().high)
        assertEquals(1L, stats.snapshot().withoutNotification)
        assertEquals(0L, stats.snapshot().withNotification)
    }

    @Test
    fun `given notifications disabled or a blocked channel when judging visibility then it does not count`() {
        assertFalse(countsAsVisibleNotification(notificationsEnabled = false, channelImportance = NotificationManager.IMPORTANCE_HIGH))
        assertFalse(countsAsVisibleNotification(notificationsEnabled = true, channelImportance = NotificationManager.IMPORTANCE_NONE))
        assertTrue(countsAsVisibleNotification(notificationsEnabled = true, channelImportance = NotificationManager.IMPORTANCE_DEFAULT))
        assertFalse(countsAsVisibleNotification(notificationsEnabled = true, channelImportance = null))
        assertFalse(
            countsAsVisibleNotification(
                notificationsEnabled = true,
                channelImportance = NotificationManager.IMPORTANCE_HIGH,
                channelGroupBlocked = true,
            )
        )
        assertFalse(
            countsAsVisibleNotification(
                notificationsEnabled = true,
                channelImportance = NotificationManager.IMPORTANCE_HIGH,
                notificationsPaused = true,
            )
        )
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
    fun `given stored counters without timestamps when a new instance loads then the gap counts as without`() {
        val store = MemoryStore()
        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 2),
                bootCount = BOOT,
                openWakeElapsed = emptyList()
            )
        )

        val stats = FcmHighPriorityStats(clock = FakeClock(), store = store, bootCount = FcmBootCount { BOOT }, log = {})

        assertEquals(2L, stats.snapshot().withoutNotification)
        assertEquals(0L, stats.snapshot().withNotification)
    }

    @Test
    fun `given two stored wakes when only the older one is outside the window then the newer stays open`() {
        val store = MemoryStore()
        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 2),
                bootCount = BOOT,
                openWakeElapsed = listOf(0L, 1_000L)
            )
        )
        val stats = FcmHighPriorityStats(
            clock = FakeClock(now = FcmHighPriorityStats.WINDOW_MS + 1),
            store = store,
            bootCount = FcmBootCount { BOOT },
            log = {}
        )

        assertEquals(1L, stats.snapshot().withoutNotification)
        stats.onVisibleNotification()
        assertEquals(1L, stats.snapshot().withNotification)
        assertEquals(1L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given wakes at 0s and 30s when notifications arrive at 40s and 70s then only fifo counts both`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(30_000)
        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(10_000)
        stats.onVisibleNotification()
        clock.advance(30_000)
        stats.onVisibleNotification()

        assertEquals(2L, stats.snapshot().high)
        assertEquals(2L, stats.snapshot().withNotification)
        assertEquals(0L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given a later wake ahead of now when an older wake is still open then the later one counts as without`() {
        val clock = FakeClock()
        val stats = stats(clock)

        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.advance(1_000)
        stats.onWakeSignal(FcmOriginalPriority.HIGH)
        clock.now = 500

        assertEquals(1L, stats.snapshot().withoutNotification)
        stats.onVisibleNotification()
        assertEquals(1L, stats.snapshot().withNotification)
        assertEquals(1L, stats.snapshot().withoutNotification)
    }

    @Test
    fun `given a stored wake ahead of now when a new instance loads then it counts as without`() {
        val store = MemoryStore()
        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 1),
                bootCount = BOOT,
                openWakeElapsed = listOf(1_000L)
            )
        )

        val stats = FcmHighPriorityStats(
            clock = FakeClock(now = 999L),
            store = store,
            bootCount = FcmBootCount { BOOT },
            log = {}
        )

        assertEquals(1L, stats.snapshot().withoutNotification)
        assertEquals(0L, stats.snapshot().withNotification)
        assertEquals(emptyList<Long>(), store.read().openWakeElapsed)
    }

    @Test
    fun `given boot count 0 when a new instance loads then stored open wakes count as without`() {
        val store = MemoryStore()
        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 1),
                bootCount = 0,
                openWakeElapsed = listOf(0L)
            )
        )

        val stats = FcmHighPriorityStats(
            clock = FakeClock(),
            store = store,
            bootCount = FcmBootCount { 0 },
            log = {}
        )

        assertEquals(1L, stats.snapshot().withoutNotification)
        assertEquals(0L, stats.snapshot().withNotification)
        assertEquals(emptyList<Long>(), store.read().openWakeElapsed)
        assertEquals(0, store.read().bootCount)
    }

    @Test
    fun `given a stored wake from a known boot when the boot read is 0 then it counts as without`() {
        val store = MemoryStore()
        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 1),
                bootCount = BOOT,
                openWakeElapsed = listOf(0L)
            )
        )

        val stats = FcmHighPriorityStats(
            clock = FakeClock(),
            store = store,
            bootCount = FcmBootCount { 0 },
            log = {}
        )

        assertEquals(1L, stats.snapshot().withoutNotification)
        assertEquals(emptyList<Long>(), store.read().openWakeElapsed)
    }

    @Test
    fun `given the production clock when wiring stats then it is elapsed realtime`() {
        assertSame(ElapsedRealtimeClock, FcmHighPriorityStatsAccess.clock)
    }

    @Test
    fun `given a synchronous executor when wake and hook are posted then the caller sees both counters`() {
        val stats = installedStats()
        val context = mockk<Context>()
        var runs = 0
        FcmHighPriorityStatsAccess.replaceForTest(
            installed = stats,
            worker = Executor { command ->
                runs += 1
                command.run()
            }
        )
        FcmHighPriorityStatsAccess.visibilityReader = { _, channelId ->
            assertEquals("pings", channelId)
            FcmChannelVisibility(
                notificationsEnabled = true,
                channelImportance = NotificationManager.IMPORTANCE_HIGH,
            )
        }

        FcmHighPriorityStatsAccess.onWake(context, FcmOriginalPriority.HIGH)
        recordFcmVisibleNotification(context, "pings")

        assertEquals(2, runs)
        assertEquals(1L, stats.snapshot().high)
        assertEquals(1L, stats.snapshot().withNotification)
    }

    @Test
    fun `given an executor that only queues when a wake is posted then the caller does not run it`() {
        val stats = installedStats()
        val context = mockk<Context>()
        val queued = ArrayDeque<Runnable>()
        FcmHighPriorityStatsAccess.replaceForTest(
            installed = stats,
            worker = Executor { command -> queued.addLast(command) }
        )

        FcmHighPriorityStatsAccess.onWake(context, FcmOriginalPriority.HIGH)

        assertEquals(0L, stats.snapshot().high)
        assertEquals(1, queued.size)
        queued.removeFirst().run()
        assertEquals(1L, stats.snapshot().high)
    }

    private fun stats(clock: FakeClock, log: (String) -> Unit = {}) =
        FcmHighPriorityStats(clock = clock, store = MemoryStore(), log = log)

    private fun installedStats(): FcmHighPriorityStats =
        FcmHighPriorityStats(
            clock = FakeClock(),
            store = MemoryStore(),
            bootCount = FcmBootCount { BOOT },
            log = {},
        )

    private class FakeClock(var now: Long = 0L) : FcmMonotonicClock {
        override fun now(): Long = now
        fun advance(ms: Long) {
            now += ms
        }
    }

    private class MemoryStore : FcmHighPriorityStatsStore {
        private var snapshot = FcmHighPrioritySnapshot()
        override fun read(): FcmHighPrioritySnapshot = snapshot
        override fun write(snapshot: FcmHighPrioritySnapshot) {
            this.snapshot = snapshot
        }
    }

    private companion object {
        const val BOOT = 7
    }
}
