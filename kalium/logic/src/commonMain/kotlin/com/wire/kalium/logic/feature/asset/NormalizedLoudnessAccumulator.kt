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

/**
 * Nova E2E: builds the waveform ("normalized loudness") of an audio message from decoded PCM samples.
 *
 * Replaces AVS `AudioEffect.amplitudeGenerate`, which divides by (loudest bucket / maxValue) and therefore crashes the
 * whole app process with SIGFPE when a recording is silent or very quiet (loudest bucket < maxValue). That happened when
 * stopping a silent recording, and also in the background worker on the receiving side for a silent audio message.
 *
 * Samples are collected in small windows and merged into at most [maxSize] buckets at the end. Memory is constant: when
 * [maxWindows] windows are full, neighbouring windows are merged pairwise and the window size doubles (no OutOfMemoryError
 * for very long received files – an Error would not be caught by the builder and would crash the app again). Each bucket holds the mean absolute amplitude, scaled so the loudest bucket is
 * [maxValue]. A completely silent recording gives all zeros instead of a crash.
 */
internal class NormalizedLoudnessAccumulator(
    private var windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val maxWindows: Int = DEFAULT_MAX_WINDOWS,
) {

    init {
        require(windowSize > 0) { "windowSize must be > 0" }
        require(maxWindows >= 2 && maxWindows % 2 == 0) { "maxWindows must be even and >= 2" }
    }

    private val windowSums = LongArray(maxWindows)
    private val windowCounts = LongArray(maxWindows)
    private var windows = 0
    private var currentSum = 0L
    private var currentCount = 0

    /** Total number of samples added (all channels). */
    var sampleCount: Long = 0L
        private set

    /** Adds one sample; the sign is ignored. 16-bit range expected, larger values are clamped. */
    fun add(sample: Int) {
        val abs = if (sample == Int.MIN_VALUE) Int.MAX_VALUE else kotlin.math.abs(sample)
        currentSum += abs.coerceAtMost(MAX_SAMPLE)
        currentCount++
        sampleCount++
        if (currentCount == windowSize) closeWindow()
    }

    private fun closeWindow() {
        if (currentCount == 0) return
        windowSums[windows] = currentSum
        windowCounts[windows] = currentCount.toLong()
        windows++
        currentSum = 0L
        currentCount = 0
        if (windows == maxWindows) compact()
    }

    /** Merges neighbouring windows pairwise; later windows are collected with the doubled size. */
    private fun compact() {
        for (i in 0 until windows / 2) {
            windowSums[i] = windowSums[2 * i] + windowSums[2 * i + 1]
            windowCounts[i] = windowCounts[2 * i] + windowCounts[2 * i + 1]
        }
        windows /= 2
        if (windowSize <= Int.MAX_VALUE / 2) windowSize *= 2
    }

    /**
     * @return up to [maxSize] values in 0..[maxValue], or null when no sample was added.
     */
    fun build(maxSize: Int, maxValue: Int): IntArray? {
        require(maxSize > 0 && maxValue > 0) { "maxSize and maxValue must be > 0" }
        closeWindow()
        if (windows == 0) return null
        val buckets = minOf(maxSize, windows)
        val means = LongArray(buckets)
        for (bucket in 0 until buckets) {
            val from = (bucket.toLong() * windows / buckets).toInt()
            val to = ((bucket + 1).toLong() * windows / buckets).toInt()
            var sum = 0L
            var count = 0L
            for (w in from until to) {
                sum += windowSums[w]
                count += windowCounts[w]
            }
            means[bucket] = if (count == 0L) 0L else sum / count
        }
        val peak = means.maxOrNull() ?: 0L
        return IntArray(buckets) { i ->
            if (peak == 0L) 0 else (means[i] * maxValue / peak).toInt().coerceIn(0, maxValue)
        }
    }

    internal companion object {
        const val DEFAULT_WINDOW_SIZE = 160 // 10 ms at 16 kHz mono
        const val DEFAULT_MAX_WINDOWS = 4096 // 4096 * 16 bytes = 64 KB, always >= 2048 windows for 200 buckets
        private const val MAX_SAMPLE = 32768
    }
}
