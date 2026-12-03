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
import org.junit.jupiter.api.Assertions.assertSame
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
        assertTrue(NOVA_HALO_MAX_GLYPHS_PER_RING <= 16)
    }

    @Test
    fun givenLargeTextOnASmallPhone_thenAcceptAndHangUpStayOnScreen() {
        assertTrue(novaHaloActionsVisible(screenWidthDp = 320f, screenHeightDp = 480f, fontScale = 2f, buttonCount = 4))
        assertTrue(novaHaloActionsVisible(screenWidthDp = 320f, screenHeightDp = 480f, fontScale = 2f, buttonCount = 5))
    }

    @Test
    fun givenLargeTextInLandscape_thenAcceptAndHangUpStayOnScreen() {
        assertTrue(novaHaloActionsVisible(screenWidthDp = 480f, screenHeightDp = 320f, fontScale = 2f, buttonCount = 4))
        assertTrue(novaHaloActionsVisible(screenWidthDp = 480f, screenHeightDp = 320f, fontScale = 2f, buttonCount = 5))
    }

    @Test
    fun givenLargeTextOnAnOngoingCall_thenHangUpStaysOnScreen() {
        assertTrue(
            novaHaloOngoingActionsVisible(
                screenWidthDp = 320f,
                screenHeightDp = 480f,
                topBarDp = 64f,
                fontScale = 2f,
                buttonCount = 5,
            )
        )
        assertTrue(
            novaHaloOngoingActionsVisible(
                screenWidthDp = 480f,
                screenHeightDp = 320f,
                topBarDp = 64f,
                fontScale = 2f,
                buttonCount = 5,
            )
        )
    }

    @Test
    fun givenATallPhone_thenTheCardKeepsLabelsAndTheEncryptionLine() {
        val plan = novaHaloResolveCard(
            controlsWidthDp = 342f,
            viewportHeightDp = 800f,
            fontScale = 1f,
            buttonCount = 4,
            wide = false,
        )
        assertTrue(plan.fits)
        assertTrue(plan.showLabels)
        assertTrue(plan.showEncryption)
    }

    @Test
    fun givenNoRoomAboveTheButtons_thenThePortraitIsOmitted() {
        assertEquals(0f, novaHaloShownPortraitDp(availableHeightDp = 40f, naturalPortraitDp = 160f, fontScale = 2f))
        assertEquals(0f, novaHaloShownPortraitDp(availableHeightDp = 0f, naturalPortraitDp = 160f, fontScale = 1f))
    }

    @Test
    fun givenOngoingVideo_thenTheControlBarStaysAsShortAsTheBaselineRow() {
        val height = novaHaloCompactBarHeightDp(availableWidthDp = 360f, buttonCount = 5)
        val baseline = NOVA_HALO_VIDEO_PAD_TOP_DP + NOVA_HALO_VIDEO_BUTTON_DP + NOVA_HALO_VIDEO_PAD_BOTTOM_DP
        assertEquals(baseline, height)
        assertTrue(height <= 72f)
        val narrow = novaHaloCompactBarHeightDp(availableWidthDp = 240f, buttonCount = 5)
        assertTrue(narrow <= height)
        assertTrue(narrow > 0f)
    }

    @Test
    fun givenRinging_thenTheMotionFollowsTheSystemSettingInEveryLayout() {
        assertTrue(novaHaloRingAnimates(NovaHaloPhase.Ringing, systemAnimationsEnabled = true))
        assertFalse(novaHaloRingAnimates(NovaHaloPhase.Ringing, systemAnimationsEnabled = false))
        assertFalse(novaHaloRingAnimates(NovaHaloPhase.Active, systemAnimationsEnabled = true))
        assertFalse(novaHaloRingAnimates(NovaHaloPhase.Dimmed, systemAnimationsEnabled = true))
    }

    @Test
    fun givenARing_thenGlyphDirectionsAreCached() {
        val first = novaHaloGlyphVectors(NOVA_HALO_MAX_GLYPHS_PER_RING)
        val second = novaHaloGlyphVectors(NOVA_HALO_MAX_GLYPHS_PER_RING)
        assertSame(first, second)
        assertEquals(NOVA_HALO_MAX_GLYPHS_PER_RING, first.cos.size)
        assertEquals(1f, first.cos[0], 0.001f)
        assertEquals(0f, first.sin[0], 0.001f)
    }

    @Test
    fun givenATabletAndDoubleText_thenThePlanUsesTheCappedInnerWidth() {
        val inner = novaHaloCardInnerWidthDp(columnWidthDp = 900f, wide = true)
        assertEquals(624f, inner)
        val uncapped = novaHaloButtonsPerRow(availableWidthDp = 900f - 16f, fontScale = 2f)
        assertEquals(4, uncapped)
        assertTrue(uncapped * novaHaloButtonSlotDp(2f) > inner)
        val plan = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = 800f,
            fontScale = 2f,
            buttonCount = 4,
            wide = true,
        )
        assertEquals(3, plan.perRow)
        assertTrue(plan.perRow * novaHaloButtonSlotDp(2f) <= inner)
        assertTrue(plan.fits)
        assertTrue(plan.showLabels)
        assertTrue(plan.showEncryption)
        assertTrue(plan.heightDp <= 800f)
        assertTrue(novaHaloActionsVisible(screenWidthDp = 900f, screenHeightDp = 900f, fontScale = 2f, buttonCount = 4, wide = true))
    }

    @Test
    fun givenVideoRinging_thenTheEncryptionHintStaysAndTheCardFitsTheBudget() {
        val inner = novaHaloCardInnerWidthDp(columnWidthDp = 320f - 32f, wide = false)
        assertEquals(272f, inner)
        assertEquals(2, novaHaloEncryptionLineCount(inner, fontScale = 2f))
        assertEquals(1, novaHaloEncryptionLineCount(innerWidthDp = 624f, fontScale = 2f))
        assertEquals(3, novaHaloEncryptionLineCount(innerWidthDp = 200f, fontScale = 2f))
        val short = novaHaloCardBudgetDp(viewportHeightDp = 220f, fontScale = 2f, innerWidthDp = inner, requireEncryption = true)
        assertEquals(160f, short)
        val shortPlan = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = short,
            fontScale = 2f,
            buttonCount = 4,
            wide = false,
            requireEncryption = true,
        )
        assertTrue(shortPlan.showEncryption)
        assertTrue(shortPlan.fits)
        assertTrue(shortPlan.heightDp <= short)
        assertTrue(shortPlan.buttonSizeDp >= 48f)
        val phone = novaHaloCardBudgetDp(viewportHeightDp = 480f, fontScale = 2f, innerWidthDp = inner, requireEncryption = true)
        val phonePlan = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = phone,
            fontScale = 2f,
            buttonCount = 4,
            wide = false,
            requireEncryption = true,
        )
        assertTrue(phonePlan.showEncryption)
        assertTrue(phonePlan.showLabels)
        assertTrue(phonePlan.fits)
        assertTrue(phonePlan.heightDp <= phone)
        val impossible = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = 0f,
            fontScale = 2f,
            buttonCount = 4,
            wide = false,
            requireEncryption = true,
        )
        assertTrue(impossible.showEncryption)
        assertFalse(impossible.fits)
    }

    @Test
    fun givenACameraPreview_thenNoProfilePictureIsLoaded() {
        assertFalse(novaHaloMayLoadProfilePicture(cameraPreview = true))
        assertTrue(novaHaloMayLoadProfilePicture(cameraPreview = false))
    }

    @Test
    fun givenOngoingAudio_thenThePlanSubtractsTheBannerAndStillFits() {
        val viewport = novaHaloOngoingViewportDp(
            screenHeightDp = 480f,
            topBarDp = 64f,
            navigationBarDp = 48f,
            bannerDp = 26f,
        )
        assertEquals(310f, viewport)
        val inner = novaHaloCardInnerWidthDp(columnWidthDp = minOf(320f, 480f) - 32f, wide = false)
        val plan = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = viewport,
            fontScale = 2f,
            buttonCount = 5,
            wide = false,
        )
        assertTrue(plan.fits)
        assertTrue(plan.heightDp <= viewport)
        assertTrue(
            novaHaloOngoingActionsVisible(
                screenWidthDp = 320f,
                screenHeightDp = 480f,
                topBarDp = 64f,
                fontScale = 2f,
                buttonCount = 5,
                navigationBarDp = 48f,
                bannerDp = 26f,
            )
        )
    }

    @Test
    fun givenDoubleText_thenTheCardLeavesRoomForANameLine() {
        assertEquals(96f, novaHaloIdentityReserveDp(2f))
        assertEquals(304f, novaHaloCardBudgetDp(viewportHeightDp = 400f, fontScale = 2f))
        val tight = novaHaloCardBudgetDp(viewportHeightDp = 100f, fontScale = 2f)
        assertEquals(76f, tight)
        val plan = novaHaloResolveCard(
            controlsWidthDp = 272f,
            viewportHeightDp = tight,
            fontScale = 2f,
            buttonCount = 4,
            wide = false,
        )
        assertTrue(plan.fits)
        assertTrue(plan.heightDp <= tight)
        assertTrue(plan.buttonSizeDp >= 48f)
    }
}
