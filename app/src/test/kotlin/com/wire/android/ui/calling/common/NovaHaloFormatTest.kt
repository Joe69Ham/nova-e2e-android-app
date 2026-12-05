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

import com.wire.kalium.logic.data.call.CallStatus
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
        assertTrue(novaHaloCompactButtonDp(availableWidthDp = 240f, buttonCount = 5) >= NOVA_HALO_BUTTON_MIN_DP)
        assertEquals(0f, novaHaloCompactButtonDp(availableWidthDp = 0f, buttonCount = 0))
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
        assertEquals(528f, inner)
        val uncapped = novaHaloButtonsPerRow(availableWidthDp = 900f - 16f, fontScale = 2f)
        assertEquals(4, uncapped)
        assertTrue(uncapped * novaHaloButtonSlotDp(2f) > inner)
        val plan = novaHaloResolveCard(
            controlsWidthDp = inner,
            viewportHeightDp = 800f,
            fontScale = 2f,
            buttonCount = 4,
        )
        assertEquals(4, plan.perRow)
        assertTrue(plan.buttonSizeDp >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(plan.primarySizeDp >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(plan.fits)
        assertTrue(plan.showLabels)
        assertTrue(plan.showEncryption)
        assertTrue(plan.heightDp <= 800f)
        assertTrue(novaHaloActionsVisible(screenWidthDp = 900f, screenHeightDp = 900f, fontScale = 2f, buttonCount = 4, wide = true))
    }

    @Test
    fun givenVideoRinging_thenTheEncryptionHintStaysAndTheCardFitsTheBudget() {
        val inner = novaHaloCardInnerWidthDp(columnWidthDp = 320f - 32f, wide = false)
        assertEquals(256f, inner)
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
            requireEncryption = true,
        )
        assertTrue(impossible.showEncryption)
        assertFalse(impossible.fits)
        assertTrue(impossible.buttonSizeDp >= NOVA_HALO_BUTTON_MIN_DP)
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
        )
        assertTrue(plan.fits)
        assertTrue(plan.heightDp <= tight)
        assertTrue(plan.buttonSizeDp >= 48f)
    }

    @Test
    fun givenTheCodexShortCard_thenButtonsStayAtLeast48AndDoNotScroll() {
        val plan = novaHaloResolveCard(
            controlsWidthDp = 272f,
            viewportHeightDp = 112f,
            fontScale = 2f,
            buttonCount = 4,
            requireEncryption = true,
        )
        assertFalse(plan.fits)
        assertEquals(4, plan.perRow)
        assertTrue(plan.buttonSizeDp >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(plan.primarySizeDp >= NOVA_HALO_BUTTON_MIN_DP)
        val crushed = novaHaloFitButtons(contentWidthDp = 0f, buttonCount = 4, primaryCount = 2)
        assertFalse(crushed.scrolls)
        assertTrue(crushed.hideLabels)
        assertTrue(crushed.regularDp >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(crushed.primaryDp >= NOVA_HALO_BUTTON_MIN_DP)
        val five = novaHaloFitButtons(contentWidthDp = 600f, buttonCount = 5, primaryCount = 1)
        assertEquals(NOVA_HALO_BUTTON_PHONE_FIVE_DP, five.regularDp)
        assertEquals(NOVA_HALO_BUTTON_WIDE_FIVE_DP, five.primaryDp)
        assertFalse(five.scrolls)
    }

    @Test
    fun givenPortraitCallSizes_thenTheCircleSitsAt36PercentAndClearsTheCard() {
        val textBelow = 36f + NOVA_HALO_NAME_TO_ACCENT_DP + NOVA_HALO_ACCENT_HEIGHT_DP +
            NOVA_HALO_ACCENT_TO_STATUS_DP + 20f
        val cardHeight = 180f
        val cases = listOf(
            floatArrayOf(360f, 640f, 0f),
            floatArrayOf(393f, 852f, 0f),
            floatArrayOf(440f, 956f, 0f),
            floatArrayOf(820f, 1180f, 1f),
        )
        cases.forEach { size ->
            val wide = size[2] == 1f
            val placed = novaHaloPlaceCircle(
                viewWidthDp = size[0],
                viewHeightDp = size[1],
                wide = wide,
                textBelowCircleDp = textBelow,
                cardTopDp = size[1] - cardHeight,
                topLimitDp = 72f,
            )
            assertEquals(NOVA_HALO_CIRCLE_CENTER_FRACTION, placed.centerFraction, NOVA_HALO_CENTER_TOLERANCE)
            assertTrue(placed.statusToCardDp >= NOVA_HALO_STATUS_TO_CARD_DP)
        }
    }

    @Test
    fun givenAShortLandscapeTablet_thenTheStatusGapWinsOverThe36PercentCenter() {
        val placed = novaHaloPlaceCircle(
            viewWidthDp = 1180f,
            viewHeightDp = 820f,
            wide = true,
            textBelowCircleDp = 80f,
            cardTopDp = 540f,
            topLimitDp = 60f,
        )
        assertTrue(placed.statusToCardDp >= NOVA_HALO_STATUS_TO_CARD_DP - 0.01f)
        assertTrue(placed.diameterDp <= NOVA_HALO_CIRCLE_MAX_TABLET_DP)
        assertTrue(placed.centerFraction < NOVA_HALO_CIRCLE_CENTER_FRACTION - NOVA_HALO_CENTER_TOLERANCE)
    }

    @Test
    fun givenAnIncomingCall_thenTheSelfPreviewDoesNotStart() {
        assertFalse(novaHaloMayStartSelfPreview(outgoing = false, cameraOn = true))
        assertFalse(novaHaloMayStartSelfPreview(outgoing = false, cameraOn = false))
        assertFalse(novaHaloMayStartSelfPreview(outgoing = true, cameraOn = false))
        assertTrue(novaHaloMayStartSelfPreview(outgoing = true, cameraOn = true))
        assertFalse(novaHaloMayStartEstablishedSelfPreview(established = false, cameraOn = true))
        assertTrue(novaHaloMayStartEstablishedSelfPreview(established = true, cameraOn = true))
    }

    @Test
    fun givenReducedEffectsOrNoWindowBlur_thenTheCardIsOpaqueInsteadOfBlurred() {
        val reduced = novaHaloGlassFlags(
            apiAtLeast31 = true,
            animationsEnabled = false,
            windowBlursEnabled = true,
            highContrast = false,
        )
        assertTrue(reduced.opaque)
        assertFalse(reduced.blur)
        val legacy = novaHaloGlassFlags(
            apiAtLeast31 = false,
            animationsEnabled = true,
            windowBlursEnabled = false,
            highContrast = true,
        )
        assertFalse(legacy.opaque)
        assertFalse(legacy.blur)
        assertTrue(legacy.highContrast)
        val frosted = novaHaloGlassFlags(
            apiAtLeast31 = true,
            animationsEnabled = true,
            windowBlursEnabled = true,
            highContrast = false,
        )
        assertFalse(frosted.opaque)
        assertTrue(frosted.blur)
        val blurOff = novaHaloGlassFlags(
            apiAtLeast31 = true,
            animationsEnabled = true,
            windowBlursEnabled = false,
            highContrast = false,
        )
        assertTrue(blurOff.opaque)
        assertFalse(blurOff.blur)
    }

    @Test
    fun givenIncomingVideo_thenTheContactPhotoIsNotPassed() {
        assertFalse(novaHaloPassContactPhoto(cameraOn = true))
        assertTrue(novaHaloPassContactPhoto(cameraOn = false))
    }

    @Test
    fun givenOutgoingAudio_thenTheCameraPreviewIsNotComposed() {
        assertFalse(novaHaloComposeOutgoingPreview(cameraOn = false))
        assertTrue(novaHaloComposeOutgoingPreview(cameraOn = true))
    }

    @Test
    fun givenSixVideoButtonsAt320Dp_thenTheRowFitsAndHangUpStaysVisible() {
        val row = novaHaloCompactRow(availableWidthDp = 320f, buttonCount = 6)
        assertEquals(50f, row.buttonDp)
        assertEquals(NOVA_HALO_ROW_GUTTER_DP, row.gapDp)
        assertFalse(row.scrolls)
        assertTrue(row.buttonDp >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(6f * row.buttonDp + 5f * row.gapDp <= 320f)
        assertTrue(novaHaloCompactHangUpVisible(availableWidthDp = 320f, buttonCount = 6))

        val five = novaHaloCompactRow(availableWidthDp = 360f, buttonCount = 5)
        assertEquals(NOVA_HALO_VIDEO_BUTTON_DP, five.buttonDp)
        assertEquals(NOVA_HALO_VIDEO_GAP_DP, five.gapDp)
        assertFalse(five.scrolls)

        val narrow = novaHaloCompactRow(availableWidthDp = 240f, buttonCount = 5)
        assertEquals(NOVA_HALO_BUTTON_MIN_DP, narrow.buttonDp)
        assertEquals(NOVA_HALO_ROW_GUTTER_DP, narrow.gapDp)
        assertTrue(narrow.scrolls)
        assertFalse(novaHaloCompactHangUpVisible(availableWidthDp = 240f, buttonCount = 5))
    }

    @Test
    fun givenNoViewHeight_thenTheStatusGapStaysAt16() {
        val placed = novaHaloPlaceCircle(
            viewWidthDp = 360f,
            viewHeightDp = 0f,
            wide = false,
            textBelowCircleDp = 80f,
            cardTopDp = 100f,
            topLimitDp = 20f,
        )
        assertEquals(NOVA_HALO_STATUS_TO_CARD_DP, placed.statusToCardDp)
        assertEquals(0f, placed.diameterDp)
        assertEquals(0f, placed.textLimitDp)
        assertEquals(0f, placed.centerFraction)
    }

    @Test
    fun givenTextThatStillCrossesTheCard_thenTheCircleGoesAndTheTextIsCapped() {
        val cardTop = 160f
        val placed = novaHaloPlaceCircle(
            viewWidthDp = 400f,
            viewHeightDp = 300f,
            wide = false,
            textBelowCircleDp = 200f,
            cardTopDp = cardTop,
            topLimitDp = 40f,
        )
        assertEquals(0f, placed.diameterDp)
        assertTrue(placed.statusToCardDp >= NOVA_HALO_STATUS_TO_CARD_DP)
        val nameTop = placed.centerYDp + NOVA_HALO_CIRCLE_TO_NAME_DP
        assertTrue(nameTop + placed.textLimitDp <= cardTop - NOVA_HALO_STATUS_TO_CARD_DP + 0.01f)
        assertTrue(placed.textLimitDp > 0f)
    }

    @Test
    fun givenEdgeToEdgeWindows_thenTheCircleCenterIs36PercentOfTheWindowIncludingTheStatusBar() {
        // Ringing, outgoing and ongoing all use this window center. The status bar is already
        // inside the window height. Adding it again pulls the center out of the 1% band.
        assertWindowCenter(windowDp = 640, statusBarDp = 24)
        assertWindowCenter(windowDp = 800, statusBarDp = 48)
    }

    private fun assertWindowCenter(windowDp: Int, statusBarDp: Int) {
        val window = windowDp.toFloat()
        val status = statusBarDp.toFloat()
        val edgeToEdge = novaHaloCircleCenterPx(windowHeightPx = windowDp, originYPx = 0)
        assertEquals(window * NOVA_HALO_CIRCLE_CENTER_FRACTION, edgeToEdge, 0.01f)
        assertEquals(
            NOVA_HALO_CIRCLE_CENTER_FRACTION,
            edgeToEdge / window,
            NOVA_HALO_CENTER_TOLERANCE,
        )
        val countedTwice = (window + status) * NOVA_HALO_CIRCLE_CENTER_FRACTION - status
        assertTrue(edgeToEdge - countedTwice > window * NOVA_HALO_CENTER_TOLERANCE)

        val surfaceBelowStatusBar = windowDp - statusBarDp
        val measuredWindow = novaHaloWindowHeightPx(surfaceBelowStatusBar, statusBarDp)
        assertEquals(windowDp, measuredWindow)
        val centerInSurface = novaHaloCircleCenterPx(measuredWindow, statusBarDp)
        assertEquals(edgeToEdge, centerInSurface + status, 0.01f)

        val placed = novaHaloPlaceCircle(
            viewWidthDp = 360f,
            viewHeightDp = window,
            wide = false,
            textBelowCircleDp = 76f,
            cardTopDp = window - 160f,
            topLimitDp = 72f,
            wantedCenterDp = edgeToEdge,
        )
        assertEquals(NOVA_HALO_CIRCLE_CENTER_FRACTION, placed.centerFraction, NOVA_HALO_CENTER_TOLERANCE)
        assertEquals(edgeToEdge, placed.centerYDp, window * NOVA_HALO_CENTER_TOLERANCE)
        assertTrue(placed.statusToCardDp >= NOVA_HALO_STATUS_TO_CARD_DP)
    }

    @Test
    fun givenAShortWindowAfterSystemBars_thenTheNameAndStatusKeepALine() {
        val fontScale = 2f
        val viewHeight = 360f
        val topChrome = 24f
        val bottomChrome = 48f
        val wordmark = 32f
        val floor = novaHaloIdentityFloorDp(fontScale)
        val viewport = novaHaloCardViewportDp(viewHeight, topChrome, bottomChrome, wordmark, fontScale)
        assertEquals(132f, floor, 0.01f)
        assertTrue(viewport > 0f)
        val cardTop = viewHeight - bottomChrome - viewport
        val placed = novaHaloPlaceCircle(
            viewWidthDp = 640f,
            viewHeightDp = viewHeight,
            wide = false,
            textBelowCircleDp = floor + 80f,
            cardTopDp = cardTop,
            topLimitDp = topChrome + wordmark,
        )
        assertTrue(placed.diameterDp == 0f || placed.diameterDp + 0.01f >= NOVA_HALO_CIRCLE_MIN_DP)
        assertTrue(placed.statusToCardDp + 0.01f >= NOVA_HALO_STATUS_TO_CARD_DP)
        assertTrue(placed.textLimitDp + 0.01f >= floor)
        val nameTop = placed.centerYDp + if (placed.diameterDp == 0f) {
            NOVA_HALO_CIRCLE_TO_NAME_DP
        } else {
            placed.diameterDp / 2f + NOVA_HALO_CIRCLE_TO_NAME_DP
        }
        assertTrue(nameTop + floor <= cardTop - NOVA_HALO_STATUS_TO_CARD_DP + 0.05f)
    }

    @Test
    fun givenFiveButtonsAt300_320And360Dp_thenEachTargetStaysAtLeast48AndHangUpStaysOnScreen() {
        val rowAtFloor = 5f * NOVA_HALO_BUTTON_MIN_DP + 4f * NOVA_HALO_ROW_GUTTER_DP
        assertEquals(256f, rowAtFloor, 0.01f)
        listOf(1, 2).forEach { primaries ->
            val narrow = novaHaloButtonChrome(300f, buttonCount = 5, primaryCount = primaries)
            assertFalse(narrow.fit.scrolls)
            assertTrue(narrow.fit.hideLabels)
            assertEquals(NOVA_HALO_CARD_PAD_H_MIN_DP, narrow.cardPadHDp)
            assertEquals(14f, narrow.outerInsetDp, 0.01f)
            assertEquals(NOVA_HALO_BUTTON_MIN_DP, narrow.fit.regularDp, 0.01f)
            assertEquals(NOVA_HALO_BUTTON_MIN_DP, narrow.fit.primaryDp, 0.01f)
            assertEquals(NOVA_HALO_ROW_GUTTER_DP, narrow.fit.gapDp)
            assertTrue(rowAtFloor <= narrow.contentWidthDp + 0.05f)
            val used = rowAtFloor + 2f * narrow.cardPadHDp + 2f * narrow.outerInsetDp
            assertTrue(used <= 300.05f)
            val narrowPlan = novaHaloResolveCard(
                controlsWidthDp = narrow.contentWidthDp,
                viewportHeightDp = 640f,
                fontScale = 1f,
                buttonCount = 5,
                primaryCount = primaries,
                cardPadHDp = narrow.cardPadHDp,
                forceHideLabels = narrow.fit.hideLabels,
            )
            assertFalse(narrowPlan.scrolls)
            assertFalse(narrowPlan.showLabels)
            assertEquals(NOVA_HALO_CARD_PAD_H_MIN_DP, narrowPlan.cardPadHDp)
            assertTrue(narrowPlan.buttonSizeDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
            assertTrue(narrowPlan.primarySizeDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)

            listOf(320f, 360f).forEach { window ->
                val chrome = novaHaloButtonChrome(window, buttonCount = 5, primaryCount = primaries)
                assertFalse(chrome.fit.scrolls)
                assertFalse(chrome.fit.hideLabels)
                assertEquals(NOVA_HALO_CARD_PAD_H_DP, chrome.cardPadHDp)
                assertEquals(NOVA_HALO_STAGE_HORIZONTAL_INSET_DP, chrome.outerInsetDp)
                assertTrue(chrome.fit.regularDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
                assertTrue(chrome.fit.primaryDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
                assertTrue(chrome.fit.gapDp + 0.01f >= NOVA_HALO_ROW_GUTTER_DP)
                val width = (5 - primaries) * chrome.fit.regularDp +
                    primaries * chrome.fit.primaryDp + 4f * chrome.fit.gapDp
                assertTrue(width <= chrome.contentWidthDp + 0.05f)
                val plan = novaHaloResolveCard(
                    controlsWidthDp = chrome.contentWidthDp,
                    viewportHeightDp = 640f,
                    fontScale = 1f,
                    buttonCount = 5,
                    primaryCount = primaries,
                    cardPadHDp = chrome.cardPadHDp,
                    forceHideLabels = chrome.fit.hideLabels,
                )
                assertFalse(plan.scrolls)
                assertTrue(plan.showLabels)
                assertTrue(plan.buttonSizeDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
                assertTrue(plan.primarySizeDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
            }
        }
        assertTrue(novaHaloButtonChrome(360f, buttonCount = 5, primaryCount = 1).fit.regularDp > NOVA_HALO_BUTTON_MIN_DP)
        val crushed = novaHaloButtonChrome(240f, buttonCount = 5, primaryCount = 1)
        assertFalse(crushed.fit.scrolls)
        assertTrue(crushed.fit.hideLabels)
        assertTrue(crushed.fit.regularDp + 0.01f >= NOVA_HALO_BUTTON_MIN_DP)
        assertEquals(0f, crushed.outerInsetDp, 0.01f)
        assertEquals(NOVA_HALO_CARD_PAD_H_MIN_DP, crushed.cardPadHDp)
    }

    @Test
    fun givenAShortWindow_thenSecurityStaysAndTheNameGoesToOneLine() {
        val security = 72f
        val full = 180f
        val compact = 90f
        val tight = novaHaloChooseIdentity(
            fullBlockDp = full,
            compactBlockDp = compact,
            securityDp = security,
            textLimitDp = 40f,
        )
        assertTrue(tight.compactName)
        assertEquals(security, tight.securityDp)
        assertEquals(compact, tight.drawnDp, 0.01f)
        assertTrue(tight.drawnDp + 0.01f >= tight.securityDp)

        val roomy = novaHaloChooseIdentity(full, compact, security, textLimitDp = 400f)
        assertFalse(roomy.compactName)
        assertEquals(full, roomy.drawnDp, 0.01f)
        assertEquals(security, roomy.securityDp)

        val floor = novaHaloIdentityFloorDp(2f)
        val scaledSecurity = 64f
        val landscape = novaHaloChooseIdentity(
            fullBlockDp = floor + 48f + scaledSecurity,
            compactBlockDp = floor + scaledSecurity,
            securityDp = scaledSecurity,
            textLimitDp = floor,
        )
        assertTrue(landscape.compactName)
        assertEquals(floor + scaledSecurity, landscape.drawnDp, 0.01f)

        val placed = novaHaloPlaceCircle(
            viewWidthDp = 640f,
            viewHeightDp = 320f,
            wide = false,
            textBelowCircleDp = full,
            cardTopDp = 220f,
            topLimitDp = 48f,
        )
        assertTrue(placed.diameterDp == 0f || placed.diameterDp + 0.01f >= NOVA_HALO_CIRCLE_MIN_DP)
        val afterCircle = novaHaloChooseIdentity(full, compact, security, placed.textLimitDp)
        assertEquals(security, afterCircle.securityDp)
        assertTrue(afterCircle.drawnDp + 0.01f >= afterCircle.securityDp)

        val preferred = 180f
        val cardTop = 220f
        val shifted = novaHaloIdentityNameTopDp(preferred, compact, cardTop)
        assertEquals(cardTop - NOVA_HALO_STATUS_TO_CARD_DP - compact, shifted, 0.01f)
        assertTrue(shifted + compact <= cardTop - NOVA_HALO_STATUS_TO_CARD_DP + 0.01f)
        val roomyTop = novaHaloIdentityNameTopDp(preferredNameTopDp = 40f, titleHeightDp = compact, cardTopDp = cardTop)
        assertEquals(40f, roomyTop, 0.01f)
    }

    @Test
    fun givenOngoingVideoOrAGroup_thenTheDesignDCardIsNotUsed() {
        assertTrue(novaHaloOngoingUsesDesignD(audioOnly = true, groupCall = false))
        assertFalse(novaHaloOngoingUsesDesignD(audioOnly = true, groupCall = true))
        assertFalse(novaHaloOngoingUsesDesignD(audioOnly = false, groupCall = false))
        assertFalse(novaHaloOngoingUsesDesignD(audioOnly = false, groupCall = true))
        assertTrue(NOVA_HALO_VIDEO_BUTTON_DP >= NOVA_HALO_BUTTON_MIN_DP)
        assertTrue(5f * NOVA_HALO_VIDEO_BUTTON_DP <= 300f)
    }

    @Test
    fun givenIncomingVideo_thenTheCameraWaitsUntilTheCallIsEstablished() {
        assertTrue(
            novaHaloIncomingOneToOneVideo(isIncomingVideo = true, oneToOne = true, conversationTypeKnown = true),
        )
        assertFalse(
            novaHaloIncomingOneToOneVideo(isIncomingVideo = true, oneToOne = false, conversationTypeKnown = true),
        )
        assertFalse(
            novaHaloIncomingOneToOneVideo(isIncomingVideo = false, oneToOne = true, conversationTypeKnown = true),
        )
        assertFalse(
            novaHaloIncomingOneToOneVideo(isIncomingVideo = true, oneToOne = true, conversationTypeKnown = false),
        )

        assertTrue(novaHaloDeferIncomingCamera(isIncoming = true, status = CallStatus.INCOMING))
        assertTrue(novaHaloDeferIncomingCamera(isIncoming = true, status = CallStatus.ANSWERED))
        assertTrue(novaHaloDeferIncomingCamera(isIncoming = true, status = CallStatus.STILL_ONGOING))
        assertFalse(novaHaloDeferIncomingCamera(isIncoming = true, status = CallStatus.ESTABLISHED))
        assertFalse(novaHaloDeferIncomingCamera(isIncoming = false, status = CallStatus.STARTED))
        assertFalse(novaHaloDeferIncomingCamera(isIncoming = false, status = CallStatus.ANSWERED))
        assertFalse(novaHaloDeferIncomingCamera(isIncoming = false, status = CallStatus.CLOSED))

        assertFalse(
            novaHaloShouldStartRequestedCamera(
                isIncoming = true,
                status = CallStatus.INCOMING,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertFalse(
            novaHaloShouldStartRequestedCamera(
                isIncoming = true,
                status = CallStatus.ANSWERED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertTrue(
            novaHaloShouldStartRequestedCamera(
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertFalse(
            novaHaloShouldStartRequestedCamera(
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = false,
                cameraOn = false,
            )
        )
        assertFalse(
            novaHaloShouldStartRequestedCamera(
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = true,
            )
        )
        assertFalse(
            novaHaloShouldStartRequestedCamera(
                isIncoming = false,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )

        assertTrue(novaHaloCameraShown(cameraOn = false, cameraRequested = true, established = false))
        assertFalse(novaHaloCameraShown(cameraOn = false, cameraRequested = true, established = true))
        assertTrue(novaHaloCameraShown(cameraOn = true, cameraRequested = false, established = true))

        assertFalse(
            novaHaloMayApplyIncomingCamera(
                sameCall = false,
                resumed = true,
                keyguardLocked = false,
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertFalse(
            novaHaloMayApplyIncomingCamera(
                sameCall = true,
                resumed = false,
                keyguardLocked = false,
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertFalse(
            novaHaloMayApplyIncomingCamera(
                sameCall = true,
                resumed = true,
                keyguardLocked = true,
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertTrue(
            novaHaloMayApplyIncomingCamera(
                sameCall = true,
                resumed = true,
                keyguardLocked = false,
                isIncoming = true,
                status = CallStatus.ESTABLISHED,
                cameraRequested = true,
                cameraOn = false,
            )
        )
        assertFalse(novaHaloMaySendVideoFeed(established = true, cameraOn = true, resumed = false, keyguardLocked = false))
        assertFalse(novaHaloMaySendVideoFeed(established = true, cameraOn = true, resumed = true, keyguardLocked = true))
        assertFalse(novaHaloMaySendVideoFeed(established = true, cameraOn = false, resumed = true, keyguardLocked = false))
        assertTrue(novaHaloMaySendVideoFeed(established = true, cameraOn = true, resumed = true, keyguardLocked = false))

        assertFalse(novaHaloMayClearSelfPreview(registeredByThisTile = false, showSelfCamera = false))
        assertFalse(novaHaloMayClearSelfPreview(registeredByThisTile = true, showSelfCamera = true))
        assertTrue(novaHaloMayClearSelfPreview(registeredByThisTile = true, showSelfCamera = false))
    }

    @Test
    fun given260_300And360Dp_thenHangUpStaysInTheVideoRowAndTheGlassCard() {
        listOf(300f, 360f).forEach { width ->
            val video = novaHaloFixedRow(availableWidthDp = width, buttonCount = 5)
            assertTrue(video.even)
            assertEquals(NOVA_HALO_VIDEO_BUTTON_DP, video.buttonDp)
            assertTrue(5f * video.buttonDp <= width + 0.05f)
        }
        val videoAt260 = novaHaloFixedRow(availableWidthDp = 260f, buttonCount = 5)
        assertFalse(videoAt260.even)
        assertEquals(NOVA_HALO_BUTTON_FLOOR_DP, videoAt260.buttonDp, 0.01f)
        assertEquals(5f, videoAt260.gapDp, 0.01f)
        assertTrue(videoAt260.gapDp + 0.01f >= NOVA_HALO_ROW_GUTTER_FLOOR_DP)
        val videoUsed = 5f * videoAt260.buttonDp + 4f * videoAt260.gapDp
        assertEquals(260f, videoUsed, 0.01f)
        val fourAt260 = novaHaloFixedRow(availableWidthDp = 260f, buttonCount = 4)
        assertTrue(fourAt260.even)
        assertEquals(NOVA_HALO_VIDEO_BUTTON_DP, fourAt260.buttonDp)
        val videoFloor = novaHaloFixedRow(availableWidthDp = 200f, buttonCount = 5)
        assertEquals(NOVA_HALO_BUTTON_FLOOR_DP, videoFloor.buttonDp, 0.01f)
        assertEquals(NOVA_HALO_ROW_GUTTER_FLOOR_DP, videoFloor.gapDp, 0.01f)

        listOf(1, 2).forEach { primaries ->
            val glassAt260 = novaHaloButtonChrome(260f, buttonCount = 5, primaryCount = primaries)
            assertFalse(glassAt260.fit.scrolls)
            assertTrue(glassAt260.fit.hideLabels)
            assertEquals(0f, glassAt260.outerInsetDp, 0.01f)
            assertEquals(NOVA_HALO_CARD_PAD_H_MIN_DP, glassAt260.cardPadHDp)
            assertEquals(NOVA_HALO_BUTTON_FLOOR_DP, glassAt260.fit.regularDp, 0.01f)
            assertEquals(NOVA_HALO_BUTTON_FLOOR_DP, glassAt260.fit.primaryDp, 0.01f)
            assertEquals(NOVA_HALO_ROW_GUTTER_FLOOR_DP, glassAt260.fit.gapDp, 0.01f)
            val inner = (5 - primaries) * glassAt260.fit.regularDp +
                primaries * glassAt260.fit.primaryDp + 4f * glassAt260.fit.gapDp
            assertTrue(inner <= glassAt260.contentWidthDp + 0.05f)
            val used = inner + 2f * glassAt260.cardPadHDp + 2f * glassAt260.outerInsetDp
            assertTrue(used <= 260.05f)

            val glassAt300 = novaHaloButtonChrome(300f, buttonCount = 5, primaryCount = primaries)
            assertFalse(glassAt300.fit.scrolls)
            assertEquals(NOVA_HALO_BUTTON_FLOOR_DP, glassAt300.fit.regularDp, 0.01f)
            assertEquals(NOVA_HALO_ROW_GUTTER_DP, glassAt300.fit.gapDp, 0.01f)
            assertEquals(14f, glassAt300.outerInsetDp, 0.01f)
            assertEquals(NOVA_HALO_CARD_PAD_H_MIN_DP, glassAt300.cardPadHDp)

            val glassAt360 = novaHaloButtonChrome(360f, buttonCount = 5, primaryCount = primaries)
            assertFalse(glassAt360.fit.scrolls)
            assertFalse(glassAt360.fit.hideLabels)
            assertEquals(NOVA_HALO_STAGE_HORIZONTAL_INSET_DP, glassAt360.outerInsetDp, 0.01f)
            assertEquals(NOVA_HALO_CARD_PAD_H_DP, glassAt360.cardPadHDp)
            assertTrue(glassAt360.fit.regularDp > NOVA_HALO_BUTTON_FLOOR_DP)
            assertTrue(glassAt360.fit.primaryDp > NOVA_HALO_BUTTON_FLOOR_DP)
            assertTrue(glassAt360.fit.gapDp + 0.01f >= NOVA_HALO_ROW_GUTTER_DP)
        }
    }
}
