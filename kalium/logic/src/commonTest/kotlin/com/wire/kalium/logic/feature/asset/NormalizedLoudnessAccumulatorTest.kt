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
package com.wire.kalium.logic.feature.asset

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NormalizedLoudnessAccumulatorTest {

    @Test
    fun givenNoSamples_whenBuilding_thenReturnsNull() {
        assertNull(NormalizedLoudnessAccumulator().build(200, 255))
    }

    @Test
    fun givenCompleteSilence_whenBuilding_thenReturnsZerosInsteadOfCrashing() {
        val acc = NormalizedLoudnessAccumulator(windowSize = 10)
        repeat(16_000) { acc.add(0) }
        val result = acc.build(200, 255)!!
        assertEquals(200, result.size)
        assertTrue(result.all { it == 0 })
    }

    @Test
    fun givenVeryQuietAudioBelowMaxValue_whenBuilding_thenScalesUpWithoutCrashing() {
        // AVS crashed here: loudest bucket (3) / 255 == 0 -> integer division by zero
        val acc = NormalizedLoudnessAccumulator(windowSize = 10)
        repeat(1_000) { acc.add(if (it % 2 == 0) 3 else -3) }
        repeat(1_000) { acc.add(1) }
        val result = acc.build(2, 255)!!
        assertContentEquals(intArrayOf(255, 85), result)
    }

    @Test
    fun givenLoudAndQuietHalves_whenBuilding_thenLoudestBucketIsMaxValue() {
        val acc = NormalizedLoudnessAccumulator(windowSize = 4)
        repeat(400) { acc.add(if (it % 2 == 0) 20_000 else -20_000) }
        repeat(400) { acc.add(5_000) }
        val result = acc.build(2, 255)!!
        assertContentEquals(intArrayOf(255, 63), result)
    }

    @Test
    fun givenFewerWindowsThanMaxSize_whenBuilding_thenOneValuePerWindow() {
        val acc = NormalizedLoudnessAccumulator(windowSize = 100)
        repeat(250) { acc.add(1_000) } // 2 full windows + 1 partial
        val result = acc.build(200, 255)!!
        assertEquals(3, result.size)
        assertTrue(result.all { it == 255 })
    }

    @Test
    fun givenExtremeSampleValues_whenBuilding_thenValuesStayInRange() {
        val acc = NormalizedLoudnessAccumulator(windowSize = 2)
        acc.add(Int.MIN_VALUE)
        acc.add(Int.MAX_VALUE)
        acc.add(Short.MIN_VALUE.toInt())
        acc.add(0)
        val result = acc.build(200, 255)!!
        assertEquals(2, result.size)
        assertTrue(result.all { it in 0..255 })
        assertEquals(255, result[0])
        assertEquals(4L, acc.sampleCount)
    }

    @Test
    fun givenLongRecording_whenBuilding_thenAtMostMaxSizeValues() {
        val acc = NormalizedLoudnessAccumulator()
        repeat(16_000 * 60) { acc.add(it % 1_000) } // 60 s at 16 kHz
        val result = acc.build(200, 255)!!
        assertEquals(200, result.size)
        assertTrue(result.all { it in 0..255 })
        assertEquals(255, result.max())
    }

    @Test
    fun givenMoreWindowsThanMaxWindows_whenBuilding_thenWindowsAreMergedAndShapeIsKept() {
        // windowSize 1, maxWindows 8: 1000 samples force many pairwise merges, memory stays at 8 windows
        val acc = NormalizedLoudnessAccumulator(windowSize = 1, maxWindows = 8)
        repeat(500) { acc.add(10_000) }
        repeat(500) { acc.add(-2_500) }
        val result = acc.build(2, 255)!!
        assertEquals(1000L, acc.sampleCount)
        assertEquals(2, result.size)
        assertEquals(255, result[0])
        assertTrue(result[1] in 60..70, "second half about a quarter, was ${result[1]}")
    }

    @Test
    fun givenVeryLongInputWithDefaults_whenBuilding_thenMaxSizeValuesAndNoGrowth() {
        val acc = NormalizedLoudnessAccumulator()
        repeat(48_000 * 2 * 60 * 5) { acc.add(if (it < 48_000 * 2 * 60) 8_000 else 800) } // 5 min 48 kHz stereo
        val result = acc.build(200, 255)!!
        assertEquals(200, result.size)
        assertEquals(255, result.first())
        assertTrue(result.last() in 20..30, "quiet part about a tenth, was ${result.last()}")
    }
}
