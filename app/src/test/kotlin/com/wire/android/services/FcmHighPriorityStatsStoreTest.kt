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

import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FcmHighPriorityStatsStoreTest {

    @Test
    fun `given a snapshot when it is written then only the counter boot and open keys are stored`() {
        val prefs = MemoryPrefs()
        val store = SharedPreferencesFcmHighPriorityStatsStore(prefs)

        store.write(
            FcmHighPrioritySnapshot(
                counters = FcmHighPriorityCounters(high = 4, withNotification = 1, withoutNotification = 2, normal = 3),
                bootCount = 9,
                openWakeElapsed = listOf(10L, 20L)
            )
        )

        assertEquals(1, prefs.commits)
        assertEquals(0, prefs.applies)
        assertEquals(
            setOf("high", "with", "without", "normal", "boot", "open_count", "open_0", "open_1"),
            prefs.values.keys
        )
        assertEquals(4L, prefs.values["high"])
        assertEquals(1L, prefs.values["with"])
        assertEquals(2L, prefs.values["without"])
        assertEquals(3L, prefs.values["normal"])
        assertEquals(9, prefs.values["boot"])
        assertEquals(2, prefs.values["open_count"])
        assertEquals(10L, prefs.values["open_0"])
        assertEquals(20L, prefs.values["open_1"])
        assertEquals(listOf(10L, 20L), store.read().openWakeElapsed)
    }

    @Test
    fun `given fewer open wakes when writing again then the old open keys are removed`() {
        val prefs = MemoryPrefs()
        val store = SharedPreferencesFcmHighPriorityStatsStore(prefs)
        store.write(snapshot(open = listOf(1L, 2L, 3L)))

        store.write(snapshot(open = listOf(7L)))

        assertEquals(setOf("high", "with", "without", "normal", "boot", "open_count", "open_0"), prefs.values.keys)
        assertFalse(prefs.contains("open_1"))
        assertFalse(prefs.contains("open_2"))
        assertEquals(7L, prefs.values["open_0"])
        assertEquals(1, prefs.values["open_count"])
        assertEquals(listOf(7L), store.read().openWakeElapsed)
    }

    @Test
    fun `given more open wakes than the cap when writing then the stored list is capped`() {
        val prefs = MemoryPrefs()
        val store = SharedPreferencesFcmHighPriorityStatsStore(prefs)
        val open = List(FcmHighPriorityStats.MAX_OPEN + 2) { it.toLong() }

        store.write(snapshot(open = open))

        val kept = open.take(FcmHighPriorityStats.MAX_OPEN)
        assertEquals(kept, store.read().openWakeElapsed)
        assertEquals(FcmHighPriorityStats.MAX_OPEN, prefs.values["open_count"])
        assertTrue(prefs.contains("open_${FcmHighPriorityStats.MAX_OPEN - 1}"))
        assertFalse(prefs.contains("open_${FcmHighPriorityStats.MAX_OPEN}"))
        assertFalse(prefs.contains("open_${FcmHighPriorityStats.MAX_OPEN + 1}"))
    }

    @Test
    fun `given a stored count above the cap when reading then the list is capped`() {
        val prefs = MemoryPrefs()
        prefs.values["open_count"] = FcmHighPriorityStats.MAX_OPEN + 5
        repeat(FcmHighPriorityStats.MAX_OPEN + 5) { index ->
            prefs.values["open_$index"] = index.toLong()
        }
        val store = SharedPreferencesFcmHighPriorityStatsStore(prefs)

        val open = store.read().openWakeElapsed

        assertEquals(FcmHighPriorityStats.MAX_OPEN, open.size)
        assertEquals(0L, open.first())
        assertEquals((FcmHighPriorityStats.MAX_OPEN - 1).toLong(), open.last())
    }

    private fun snapshot(open: List<Long>) = FcmHighPrioritySnapshot(
        counters = FcmHighPriorityCounters(high = open.size.toLong()),
        bootCount = 9,
        openWakeElapsed = open
    )

    private class MemoryPrefs : SharedPreferences {
        val values = linkedMapOf<String, Any>()
        var commits = 0
        var applies = 0

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: Set<String>?): MutableSet<String>? {
            val stored = values[key] as? Set<*> ?: return defValues?.toMutableSet()
            return stored.filterIsInstance<String>().toMutableSet()
        }
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = MemoryEditor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit

        private inner class MemoryEditor : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = put(key, value)
            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor = put(key, values)
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = put(key, value)
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = put(key, value)
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = put(key, value)
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = put(key, value)
            override fun remove(key: String?): SharedPreferences.Editor = put(key, null)
            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                updates.clear()
                return this
            }
            override fun commit(): Boolean {
                applyChanges()
                commits += 1
                return true
            }
            override fun apply() {
                applyChanges()
                applies += 1
            }

            private fun put(key: String?, value: Any?): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            private fun applyChanges() {
                if (clearAll) values.clear()
                updates.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
                updates.clear()
                clearAll = false
            }
        }
    }
}
