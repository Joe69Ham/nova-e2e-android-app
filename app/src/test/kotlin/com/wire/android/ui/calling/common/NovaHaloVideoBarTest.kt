/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.ceil
import kotlin.math.roundToInt

class NovaHaloVideoBarTest {

    private val windows = listOf(300f, 320f, 344f, 360f, 393f, 412f)
    private val counts = listOf(5, 6)
    private val densities = listOf(2f, 2.625f, 2.75f, 3f, 3.5f)

    /** Real bars: 1:1 video (5, no reactions), group with camera off (5 with reactions), with camera on (6). */
    private val bars = listOf(5 to false, 5 to true, 6 to true)

    @Test
    fun givenPhoneWidths_whenBarIsLaidOut_thenGapIsAtLeast4dpOrCirclesAtLeast48dpAndNothingOverlaps() {
        windows.forEach { window ->
            bars.forEach { (count, droppable) ->
                val bar = novaHaloVideoBarLayout(window, count, hasDroppable = droppable)
                val fit = novaHaloFixedRow(bar.contentWidthDp, bar.shownCount)
                val where = "window $window, $count buttons, droppable $droppable"
                assertTrue(
                    fit.gapDp + EPS >= NOVA_HALO_ROW_GUTTER_DP || fit.buttonDp + EPS >= NOVA_HALO_BUTTON_FLOOR_DP,
                    where
                )
                assertTrue(fit.buttonDp <= NOVA_HALO_VIDEO_BUTTON_DP + EPS, where)
                assertTrue(fit.gapDp >= NOVA_HALO_ROW_GUTTER_FLOOR_DP - EPS, where)
                val slot = bar.contentWidthDp / bar.shownCount
                assertEquals(slot, fit.buttonDp + fit.gapDp, EPS, where)
                val row = bar.shownCount * fit.buttonDp + (bar.shownCount - 1) * fit.gapDp
                assertTrue(row <= bar.contentWidthDp + EPS, where)
                val used = bar.contentWidthDp + 2f * bar.cardPadHDp + 2f * bar.outerInsetDp
                assertTrue(used <= window + EPS, where)
                if (!bar.hideLabels) {
                    assertEquals(NOVA_HALO_CARD_PAD_H_DP, bar.cardPadHDp, where)
                    assertTrue(fit.gapDp + EPS >= NOVA_HALO_ROW_GUTTER_DP, where)
                    assertTrue(fit.buttonDp + EPS >= NOVA_HALO_BUTTON_FLOOR_DP, where)
                }
            }
        }
    }

    @Test
    fun givenAReactionsButton_whenTheBarIsShort_thenReactionsGoBeforeTheLabelsAreHidden() {
        windows.forEach { window ->
            counts.forEach { count ->
                val bar = novaHaloVideoBarLayout(window, count, hasDroppable = true)
                val where = "window $window, $count buttons"
                if (bar.hideLabels || bar.cardPadHDp < NOVA_HALO_CARD_PAD_H_DP) {
                    assertTrue(bar.droppedExtra, where)
                    assertFalse(novaHaloVideoBarFits(fullContent(window), count - 1), where)
                }
                if (bar.droppedExtra) {
                    assertFalse(novaHaloVideoBarFits(fullContent(window), count), where)
                    assertEquals(count - 1, bar.shownCount, where)
                }
            }
        }
    }

    @Test
    fun givenSplitScreenWith6GroupButtons_thenReactionsAreDroppedAndLabelsStayWith16dpInset() {
        val bar = novaHaloVideoBarLayout(360f, 6, hasDroppable = true)
        assertTrue(bar.droppedExtra)
        assertEquals(5, bar.shownCount)
        assertFalse(bar.hideLabels)
        assertEquals(NOVA_HALO_STAGE_HORIZONTAL_INSET_DP, bar.outerInsetDp)
        assertEquals(NOVA_HALO_CARD_PAD_H_DP, bar.cardPadHDp)
        val fit = novaHaloFixedRow(bar.contentWidthDp, bar.shownCount)
        assertTrue(fit.buttonDp > NOVA_HALO_BUTTON_FLOOR_DP)
        assertTrue(fit.gapDp + EPS >= NOVA_HALO_ROW_GUTTER_DP)
    }

    @Test
    fun givenSixButtonsOnWidePhones_thenAllStayWithLabels() {
        listOf(393f, 412f).forEach { window ->
            val bar = novaHaloVideoBarLayout(window, 6, hasDroppable = true)
            assertFalse(bar.droppedExtra)
            assertFalse(bar.hideLabels)
            assertEquals(6, bar.shownCount)
        }
    }

    @Test
    fun givenFiveButtonsAt344dp_thenCirclesNoLongerTouchAndShrinkWithoutAJump() {
        val at344 = novaHaloFixedRow(novaHaloVideoBarLayout(344f, 5, false).contentWidthDp, 5)
        assertEquals(52f, at344.buttonDp, EPS)
        assertEquals(NOVA_HALO_ROW_GUTTER_DP, at344.gapDp, EPS)
        val at343 = novaHaloFixedRow(novaHaloVideoBarLayout(343f, 5, false).contentWidthDp, 5)
        assertEquals(51.8f, at343.buttonDp, EPS)
        val at364 = novaHaloFixedRow(novaHaloVideoBarLayout(364f, 5, false).contentWidthDp, 5)
        assertEquals(NOVA_HALO_VIDEO_BUTTON_DP, at364.buttonDp, EPS)
        assertEquals(NOVA_HALO_ROW_GUTTER_DP, at364.gapDp, EPS)
    }

    @Test
    fun givenAWidthSweep_thenTheCircleNeverJumpsAndNeverShrinksAsTheWindowGrows() {
        counts.forEach { count ->
            var previous = 0f
            var window = 280f
            while (window <= 460f) {
                val bar = novaHaloVideoBarLayout(window, count, hasDroppable = false)
                val circle = novaHaloFixedRow(bar.contentWidthDp, bar.shownCount).buttonDp
                val where = "window $window, $count buttons"
                assertTrue(circle + EPS >= previous, where)
                if (previous > 0f) assertTrue(circle - previous <= SWEEP_STEP_DP + EPS, where)
                previous = circle
                window += SWEEP_STEP_DP
            }
        }
    }

    @Test
    fun givenWholePixelSlots_thenTheyAddUpAndDifferByAtMostOnePixel() {
        listOf(0, 1, 7, 659, 700, 735, 1081).forEach { content ->
            (1..6).forEach { count ->
                val slots = novaHaloSlotWidthsPx(content, count)
                assertEquals(count, slots.size)
                assertEquals(content, slots.sum())
                assertTrue(slots.max() - slots.min() <= 1)
                if ((count - content % count) % 2 == 0) assertEquals(slots, slots.reversed())
            }
        }
        assertTrue(novaHaloSlotWidthsPx(100, 0).isEmpty())
    }

    @Test
    fun givenRealDensities_whenSlotsAreWholePixels_thenCirclesKeepTheirGapAndNeverOverlap() {
        densities.forEach { d ->
            windows.forEach { window ->
                bars.forEach { (count, droppable) ->
                    val windowPx = (window * d).roundToInt()
                    val bar = novaHaloVideoBarLayoutPx(windowPx, d, count, hasDroppable = droppable)
                    val where = "density $d, window $window, $count buttons, droppable $droppable"
                    assertPixelBar(bar, windowPx, d, droppable, where)
                }
            }
        }
    }

    @Test
    fun givenAPixelSweepWithAndWithoutReactions_thenNoJumpAndA4dpGapWheneverLabelsShow() {
        densities.forEach { d ->
            bars.forEach { (count, droppable) ->
                var previous: NovaHaloVideoBarLayout? = null
                var previousCircle = 0
                for (windowPx in (280f * d).roundToInt()..(460f * d).roundToInt()) {
                    val bar = novaHaloVideoBarLayoutPx(windowPx, d, count, hasDroppable = droppable)
                    val where = "density $d, window $windowPx px, $count buttons, droppable $droppable"
                    val circle = assertPixelBar(bar, windowPx, d, droppable, where)
                    val before = previous
                    // With the same buttons the circle only grows, and by at most one pixel per window pixel.
                    if (before != null && before.shownCount == bar.shownCount) {
                        assertTrue(circle >= previousCircle, where)
                        if (before.hideLabels == bar.hideLabels) assertTrue(circle - previousCircle <= 1, where)
                    }
                    previous = bar
                    previousCircle = circle
                }
            }
        }
    }

    @Test
    fun givenSixButtonsAt376dpAndDensity2625_thenReactionsStayOutUntilEverySlotHoldsCircleAndGap() {
        val d = 2.625f
        val slotPx = novaHaloVideoBarSlotPx(d)
        assertEquals(126 + 11, slotPx)
        listOf(986, 987).forEach { windowPx ->
            val bar = novaHaloVideoBarLayoutPx(windowPx, d, 6, hasDroppable = true)
            assertTrue(bar.droppedExtra, "window $windowPx px")
            assertFalse(bar.hideLabels, "window $windowPx px")
            assertEquals(5, bar.shownCount, "window $windowPx px")
        }
        var windowPx = 987
        while (novaHaloVideoBarLayoutPx(windowPx, d, 6, hasDroppable = true).droppedExtra) windowPx++
        assertEquals(990, windowPx)
        val back = novaHaloVideoBarLayoutPx(windowPx, d, 6, hasDroppable = true)
        val slots = novaHaloSlotWidthsPx(back.contentWidthPx ?: 0, 6)
        assertTrue(slots.min() >= slotPx)
        assertEquals(126, novaHaloSlotCirclePx(slots.min(), d))
    }

    /** Checks one pixel layout like the composable draws it and returns the circle diameter in pixels. */
    private fun assertPixelBar(
        bar: NovaHaloVideoBarLayout,
        windowPx: Int,
        d: Float,
        droppable: Boolean,
        where: String,
    ): Int {
        val outerPx = (bar.outerInsetDp * d).roundToInt()
        val padPx = (bar.cardPadHDp * d).roundToInt()
        val contentPx = bar.contentWidthPx ?: -1
        assertEquals(windowPx - 2 * outerPx - 2 * padPx, contentPx, where)
        val slots = novaHaloSlotWidthsPx(contentPx, bar.shownCount)
        assertEquals(contentPx, slots.sum(), where)
        val circle = novaHaloSlotCirclePx(slots.min(), d)
        val floorPx = (NOVA_HALO_BUTTON_FLOOR_DP * d).roundToInt()
        val gapPx = ceil(NOVA_HALO_ROW_GUTTER_DP * d - 0.001f).toInt()
        assertTrue(circle <= (NOVA_HALO_VIDEO_BUTTON_DP * d).roundToInt(), where)
        // Neighbouring circles are one slot apart minus one circle: never touching.
        assertTrue(slots.min() - circle >= 1, where)
        if (!bar.hideLabels) {
            assertEquals((NOVA_HALO_CARD_PAD_H_DP * d).roundToInt(), padPx, where)
            assertTrue(circle >= floorPx, where)
            assertTrue(slots.min() - circle >= gapPx, where)
        }
        if (droppable && (bar.hideLabels || padPx < (NOVA_HALO_CARD_PAD_H_DP * d).roundToInt())) {
            assertTrue(bar.droppedExtra, where)
        }
        return circle
    }

    @Test
    fun givenSlotsAtDensity3_thenTheCircleFollowsTheSlotBetween48And56dp() {
        // 3 px per dp: 52 dp slot -> 48 dp circle, 58 dp -> 54 dp, 60 dp and more -> 56 dp
        assertEquals(144, novaHaloSlotCirclePx(156, 3f))
        assertEquals(162, novaHaloSlotCirclePx(174, 3f))
        assertEquals(168, novaHaloSlotCirclePx(180, 3f))
        assertEquals(168, novaHaloSlotCirclePx(240, 3f))
        // under 52 dp: 48 dp with at least 1 dp gap, then smaller
        assertEquals(144, novaHaloSlotCirclePx(150, 3f))
        assertEquals(141, novaHaloSlotCirclePx(144, 3f))
        assertEquals(0, novaHaloSlotCirclePx(0, 3f))
    }

    private fun fullContent(window: Float): Float =
        window - 2f * NOVA_HALO_STAGE_HORIZONTAL_INSET_DP - 2f * NOVA_HALO_CARD_PAD_H_DP

    private companion object {
        const val EPS = 0.01f
        const val SWEEP_STEP_DP = 0.5f
    }
}
