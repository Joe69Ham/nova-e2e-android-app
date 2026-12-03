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

class NovaHaloFormatTest {

    @Test
    fun givenANarrowPhone_thenFewerButtonsShareTheRowAndTheLastOneStaysInTheCard() {
        val perRow = novaHaloButtonsPerRow(availableWidthDp = 280f, fontScale = 1f)
        val buttons = 6
        val rows = novaHaloButtonRowCount(buttons, perRow)
        assertEquals(2, perRow)
        assertEquals(3, rows)
        assertTrue(novaHaloHangUpVisible(buttonCount = buttons, perRow = perRow, visibleRows = rows))
    }

    @Test
    fun givenLargeText_thenEachRowHoldsFewerButtonsSoTheLabelCanUseTheWidth() {
        val normal = novaHaloButtonsPerRow(availableWidthDp = 360f, fontScale = 1f)
        val large = novaHaloButtonsPerRow(availableWidthDp = 360f, fontScale = 2f)
        assertTrue(large < normal)
        assertEquals(1, large)
        val rows = novaHaloButtonRowCount(buttonCount = 5, perRow = large)
        assertTrue(novaHaloHangUpVisible(buttonCount = 5, perRow = large, visibleRows = rows))
    }

    @Test
    fun givenTheCardIsClippedToOneRow_thenHangUpOnALaterRowIsNotVisible() {
        val perRow = novaHaloButtonsPerRow(availableWidthDp = 280f, fontScale = 1f)
        assertFalse(novaHaloHangUpVisible(buttonCount = 6, perRow = perRow, visibleRows = 1))
    }

    @Test
    fun givenMeasuredContentShorterThanTheSpace_thenTheIdentityDoesNotScroll() {
        assertFalse(
            novaHaloIdentityScrolls(availableHeightDp = 800f, measuredContentHeightDp = 400f, fontScale = 1f)
        )
        assertFalse(
            novaHaloIdentityScrolls(availableHeightDp = 300f, measuredContentHeightDp = 200f, fontScale = 1f)
        )
    }

    @Test
    fun givenMeasuredContentTallerThanTheSpace_thenTheIdentityScrolls() {
        assertTrue(
            novaHaloIdentityScrolls(availableHeightDp = 400f, measuredContentHeightDp = 420f, fontScale = 1f)
        )
        assertTrue(
            novaHaloIdentityScrolls(availableHeightDp = 0f, measuredContentHeightDp = 10f, fontScale = 1f)
        )
    }

    @Test
    fun givenLargeTextAndContentThatAlmostFillsTheSpace_thenTheIdentityScrolls() {
        assertFalse(
            novaHaloIdentityScrolls(availableHeightDp = 400f, measuredContentHeightDp = 390f, fontScale = 1f)
        )
        assertTrue(
            novaHaloIdentityScrolls(availableHeightDp = 400f, measuredContentHeightDp = 390f, fontScale = 1.8f)
        )
        assertFalse(
            novaHaloIdentityScrolls(availableHeightDp = 900f, measuredContentHeightDp = 500f, fontScale = 2f)
        )
    }

    @Test
    fun givenContentNotMeasuredYet_thenTheIdentityDoesNotScroll() {
        assertFalse(
            novaHaloIdentityScrolls(availableHeightDp = 200f, measuredContentHeightDp = 0f, fontScale = 2f)
        )
    }

    @Test
    fun givenAShortIdentitySlot_thenThePortraitShrinksButKeepsAMinimum() {
        assertEquals(160f, novaHaloPortraitCapDp(availableHeightDp = 800f, naturalPortraitDp = 160f, fontScale = 1f))
        assertEquals(72f, novaHaloPortraitCapDp(availableHeightDp = 200f, naturalPortraitDp = 160f, fontScale = 1f))
        assertEquals(40f, novaHaloPortraitCapDp(availableHeightDp = 200f, naturalPortraitDp = 40f, fontScale = 1f))
    }

    @Test
    fun givenALargeRing_thenGlyphsStayUnderTheCap() {
        assertEquals(NOVA_HALO_MAX_GLYPHS_PER_RING, novaHaloGlyphCount(circumferencePx = 10_000f, spacingPx = 10f))
        assertEquals(12, novaHaloGlyphCount(circumferencePx = 100f, spacingPx = 50f))
        assertEquals(0, novaHaloGlyphCount(circumferencePx = 0f, spacingPx = 10f))
    }
}
