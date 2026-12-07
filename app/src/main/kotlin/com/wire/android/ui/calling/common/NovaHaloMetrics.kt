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

import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** Center of the portrait circle, as a fraction of the full view height (not the safe area). */
internal const val NOVA_HALO_CIRCLE_CENTER_FRACTION = 0.36f

/**
 * Circle center inside the halo stage, in pixels.
 *
 * [stageHeightPx] is the stage's own height H, the area under the status bar.
 * [topOffsetPx] is the status-bar height T. The center in the stage is
 * 0.36 × (H + T) − T, which is 36% of the full window. Paparazzi has no status
 * bar, so T is 0 and the center stays at 36% of H. A 2272 px stage under a
 * 128 px status bar is centered at 736 px in the stage, 864 px in the window.
 */
internal fun novaHaloCircleCenterPx(stageHeightPx: Int, topOffsetPx: Int): Float {
    if (stageHeightPx <= 0) return 0f
    val offset = topOffsetPx.coerceAtLeast(0).toFloat()
    val window = stageHeightPx.toFloat() + offset
    return window * NOVA_HALO_CIRCLE_CENTER_FRACTION - offset
}

/** Circle diameter is 40% of the shorter side. On a tablet it is 40% of the width. */
internal const val NOVA_HALO_CIRCLE_SIZE_FRACTION = 0.40f

internal const val NOVA_HALO_CIRCLE_MAX_TABLET_DP = 420f

/** Padding kept around the circle so the ring is not clipped. The name is measured from the circle edge. */
internal const val NOVA_HALO_CIRCLE_PAD_DP = 8f

internal const val NOVA_HALO_CIRCLE_TO_NAME_DP = 24f

internal const val NOVA_HALO_NAME_TO_ACCENT_DP = 8f

internal const val NOVA_HALO_ACCENT_WIDTH_DP = 36f

internal const val NOVA_HALO_ACCENT_HEIGHT_DP = 2f

internal const val NOVA_HALO_ACCENT_TO_STATUS_DP = 10f

/** Status must stay at least this far above the glass card. This wins over the 36% center. */
internal const val NOVA_HALO_STATUS_TO_CARD_DP = 16f

/** Below this diameter the circle is omitted so the name and status can stay. */
internal const val NOVA_HALO_CIRCLE_MIN_DP = 48f

/** One name line at the phone size, before font scale. Matches the 36 sp line height. */
internal const val NOVA_HALO_NAME_LINE_DP = 36f

/** One status line at the phone size, before font scale. */
internal const val NOVA_HALO_STATUS_LINE_DP = 20f

internal const val NOVA_HALO_CENTER_TOLERANCE = 0.01f

internal data class NovaHaloCirclePlacement(
    val diameterDp: Float,
    val centerYDp: Float,
    val centerFraction: Float,
    val statusToCardDp: Float,
    /** How much of the measured text block may be drawn. The rest is clipped so the card stays clear. */
    val textLimitDp: Float = Float.POSITIVE_INFINITY,
)

/**
 * Diameter of the portrait circle.
 * Phone: 40% of the shorter side. Tablet: 40% of the width, and never more than 420 dp.
 */
internal fun novaHaloCircleDiameterDp(viewWidthDp: Float, viewHeightDp: Float, wide: Boolean): Float {
    if (viewWidthDp <= 0f || viewHeightDp <= 0f) return 0f
    val raw = if (wide) {
        viewWidthDp * NOVA_HALO_CIRCLE_SIZE_FRACTION
    } else {
        min(viewWidthDp, viewHeightDp) * NOVA_HALO_CIRCLE_SIZE_FRACTION
    }
    return if (wide) min(raw, NOVA_HALO_CIRCLE_MAX_TABLET_DP) else raw
}

/**
 * Puts the circle center at 36% of [viewHeightDp] when that still leaves 8 dp under the
 * wordmark and 16 dp between the status and the card.
 *
 * [textBelowCircleDp] is the measured block from the top of the name through the status.
 * The 24 dp gap from the circle edge is added here. [cardTopDp] and [topLimitDp] use the
 * same top-of-view coordinates as the center. [topLimitDp] is the bottom of the wordmark.
 * [wantedCenterDp] is the center inside this view, from [novaHaloCircleCenterPx]:
 * 36% of the window, measured from the top of the stage.
 * On a short view the center leaves the 36% band. The 16 dp gap wins: the circle shrinks
 * down to [NOVA_HALO_CIRCLE_MIN_DP], then it is omitted and the text block is capped.
 * The returned gap is never under 16 dp.
 */
@Suppress("LongParameterList")
internal fun novaHaloPlaceCircle(
    viewWidthDp: Float,
    viewHeightDp: Float,
    wide: Boolean,
    textBelowCircleDp: Float,
    cardTopDp: Float,
    topLimitDp: Float = 0f,
    wantedCenterDp: Float = Float.NaN,
): NovaHaloCirclePlacement {
    if (viewHeightDp <= 0f) {
        return NovaHaloCirclePlacement(0f, 0f, 0f, NOVA_HALO_STATUS_TO_CARD_DP, textLimitDp = 0f)
    }
    val natural = novaHaloCircleDiameterDp(viewWidthDp, viewHeightDp, wide)
    val text = textBelowCircleDp.coerceAtLeast(0f)
    val tail = NOVA_HALO_CIRCLE_TO_NAME_DP + text
    val floorTop = topLimitDp + NOVA_HALO_CIRCLE_PAD_DP
    val ceiling = cardTopDp - NOVA_HALO_STATUS_TO_CARD_DP - tail
    val low = floorTop + natural / 2f
    val high = ceiling - natural / 2f
    val wanted = if (wantedCenterDp.isFinite()) {
        wantedCenterDp
    } else {
        viewHeightDp * NOVA_HALO_CIRCLE_CENTER_FRACTION
    }
    if (high >= low) {
        val center = wanted.coerceIn(low, high)
        val gap = cardTopDp - (center + natural / 2f + tail)
        return placement(viewHeightDp, natural, center, gap, text)
    }
    val fitted = (ceiling - floorTop).coerceAtLeast(0f)
    val diameter = min(natural, fitted)
    if (diameter >= NOVA_HALO_CIRCLE_MIN_DP && ceiling >= floorTop) {
        val center = floorTop + diameter / 2f
        val gap = cardTopDp - (center + diameter / 2f + tail)
        return placement(viewHeightDp, diameter, center, gap, text)
    }
    // A circle under 48 dp would crowd the name. Omit it and keep the text that
    // still ends 16 dp above the card.
    val center = floorTop
    val nameTop = center + NOVA_HALO_CIRCLE_TO_NAME_DP
    val textLimit = (cardTopDp - NOVA_HALO_STATUS_TO_CARD_DP - nameTop).coerceAtLeast(0f)
    return placement(viewHeightDp, 0f, center, NOVA_HALO_STATUS_TO_CARD_DP, textLimit)
}

/** One name line, the accent, and one status line. Grows with [fontScale]. */
internal fun novaHaloIdentityFloorDp(fontScale: Float): Float {
    val scale = when {
        fontScale.isNaN() || fontScale < 1f -> 1f
        else -> fontScale
    }
    return (NOVA_HALO_NAME_LINE_DP + NOVA_HALO_STATUS_LINE_DP) * scale +
        NOVA_HALO_NAME_TO_ACCENT_DP +
        NOVA_HALO_ACCENT_HEIGHT_DP +
        NOVA_HALO_ACCENT_TO_STATUS_DP
}

/**
 * Height the glass card may use after the system bars and the wordmark.
 * The remainder keeps one name line, the accent, one status line, and the 16 dp gap.
 */
internal fun novaHaloCardViewportDp(
    viewHeightDp: Float,
    topChromeDp: Float,
    bottomChromeDp: Float,
    wordmarkDp: Float,
    fontScale: Float,
    extraReserveDp: Float = 0f,
): Float {
    if (viewHeightDp <= 0f) return 0f
    val open = (viewHeightDp - topChromeDp - bottomChromeDp - wordmarkDp).coerceAtLeast(0f)
    val lead = NOVA_HALO_CIRCLE_PAD_DP + NOVA_HALO_CIRCLE_TO_NAME_DP
    val reserved = lead + novaHaloIdentityFloorDp(fontScale) +
        extraReserveDp.coerceAtLeast(0f) + NOVA_HALO_STATUS_TO_CARD_DP
    return (open - reserved).coerceAtLeast(0f)
}

private fun placement(
    viewHeightDp: Float,
    diameterDp: Float,
    centerYDp: Float,
    statusToCardDp: Float,
    textLimitDp: Float,
): NovaHaloCirclePlacement = NovaHaloCirclePlacement(
    diameterDp = diameterDp,
    centerYDp = centerYDp,
    centerFraction = if (viewHeightDp == 0f) 0f else centerYDp / viewHeightDp,
    statusToCardDp = statusToCardDp.coerceAtLeast(NOVA_HALO_STATUS_TO_CARD_DP),
    textLimitDp = textLimitDp,
)

/**
 * Outgoing video before the call connects. That screen calls this with outgoing = true.
 * Incoming ringing does not use it. That preview follows [novaHaloSelfPreviewFollowsCamera].
 */
internal fun novaHaloMayStartSelfPreview(outgoing: Boolean, cameraOn: Boolean): Boolean =
    outgoing && cameraOn

/**
 * Incoming video must not hand the portrait a contact photo.
 * 58761 hid that photo whenever the camera status was set. The initials circle stays.
 */
internal fun novaHaloPassContactPhoto(cameraOn: Boolean): Boolean =
    novaHaloMayLoadProfilePicture(cameraPreview = cameraOn)

/**
 * The outgoing screen composes the camera preview only while the camera is on.
 * Composing it with the camera off clears a preview during composition, which an audio call never did.
 */
internal fun novaHaloComposeOutgoingPreview(cameraOn: Boolean): Boolean = cameraOn

/**
 * Local preview follows the camera flag.
 * At 9f90d2e17 an incoming ring and the self tile showed it whenever the camera was on,
 * including before the call was established. Locking the camera until connect is a later build.
 */
internal fun novaHaloSelfPreviewFollowsCamera(cameraOn: Boolean): Boolean = cameraOn

internal data class NovaHaloGlassFlags(
    val opaque: Boolean,
    val blur: Boolean,
    val highContrast: Boolean,
)

/**
 * Android has no "reduce transparency" switch.
 * Reduced animations, or window blurs turned off on API 31+, use the opaque card.
 * Older APIs keep the translucent veil: they cannot blur, and the spec still wants
 * the background to show through ("Schleier allein").
 */
internal fun novaHaloGlassFlags(
    apiAtLeast31: Boolean,
    animationsEnabled: Boolean,
    windowBlursEnabled: Boolean,
    highContrast: Boolean,
): NovaHaloGlassFlags {
    val reducedEffects = !animationsEnabled
    val blurDisabledBySystem = apiAtLeast31 && !windowBlursEnabled
    val opaque = reducedEffects || blurDisabledBySystem
    val blur = apiAtLeast31 && animationsEnabled && windowBlursEnabled
    return NovaHaloGlassFlags(opaque = opaque, blur = blur, highContrast = highContrast)
}

internal data class NovaHaloButtonFit(
    val regularDp: Float,
    val primaryDp: Float,
    val gapDp: Float,
    val scrolls: Boolean,
    val hideLabels: Boolean = false,
)

/**
 * One row of buttons. Five buttons start at the compact sizes (64 / 76).
 * The gap shrinks down to 4 dp, then the diameters shrink down to 48 dp.
 * Nothing goes under 48 dp, and the row does not scroll. Hang-up stays in the row.
 * When 48 dp and a 4 dp gap do not fit, the gap shrinks down to 1 dp and the diameters stay at 48 dp.
 * When 48 dp does not fit, [novaHaloButtonChrome] hides the labels and shrinks the insets.
 */
internal fun novaHaloFitButtons(
    contentWidthDp: Float,
    buttonCount: Int,
    primaryCount: Int,
): NovaHaloButtonFit {
    val count = buttonCount.coerceAtLeast(0)
    val primaries = primaryCount.coerceIn(0, count)
    val regulars = count - primaries
    val compact = count >= NOVA_HALO_FIVE_BUTTON_COUNT
    val designRegular = if (compact) NOVA_HALO_BUTTON_PHONE_FIVE_DP else NOVA_HALO_BUTTON_PHONE_DP
    val designPrimary = if (compact) NOVA_HALO_BUTTON_WIDE_FIVE_DP else NOVA_HALO_BUTTON_WIDE_DP
    val gaps = (count - 1).coerceAtLeast(0)
    val designSum = designRegular * regulars + designPrimary * primaries
    val gapAtDesign = if (gaps == 0) 0f else (contentWidthDp - designSum) / gaps.toFloat()
    val gutter = NOVA_HALO_ROW_GUTTER_DP
    val floor = NOVA_HALO_BUTTON_FLOOR_DP
    val room = contentWidthDp - gutter * gaps
    val minSum = floor * count
    val scaled = novaHaloScaleButtons(room, regulars, primaries, designPrimary / designRegular, floor)
    val lone = if (primaries > 0) designPrimary else designRegular
    return when {
        count == 0 -> NovaHaloButtonFit(0f, 0f, 0f, scrolls = false)
        contentWidthDp <= 0f -> NovaHaloButtonFit(
            regularDp = floor,
            primaryDp = floor,
            gapDp = gutter,
            scrolls = false,
            hideLabels = true,
        )
        gaps == 0 && contentWidthDp < floor -> NovaHaloButtonFit(
            regularDp = floor,
            primaryDp = floor,
            gapDp = 0f,
            scrolls = false,
            hideLabels = true,
        )
        gaps == 0 -> NovaHaloButtonFit(
            regularDp = min(lone, contentWidthDp).coerceAtLeast(floor),
            primaryDp = min(lone, contentWidthDp).coerceAtLeast(floor),
            gapDp = 0f,
            scrolls = false,
        )
        gapAtDesign >= gutter ->
            NovaHaloButtonFit(designRegular, designPrimary, gapAtDesign, scrolls = false)
        room < minSum -> {
            // gaps is at least 1 here. The previous branches handle a single button.
            val squeezedGap = ((contentWidthDp - minSum) / gaps.toFloat())
                .coerceIn(NOVA_HALO_ROW_GUTTER_FLOOR_DP, gutter)
            // Narrower than 48 dp circles with 1 dp gaps allow: every circle shrinks the same way,
            // so hang-up stays whole inside the card instead of being squeezed to nothing.
            val circle = min(floor, (contentWidthDp - squeezedGap * gaps) / (gaps + 1)).coerceAtLeast(0f)
            NovaHaloButtonFit(
                regularDp = circle,
                primaryDp = circle,
                gapDp = squeezedGap,
                scrolls = false,
                hideLabels = true,
            )
        }
        else -> NovaHaloButtonFit(
            regularDp = scaled.first.coerceAtLeast(floor),
            primaryDp = scaled.second.coerceAtLeast(floor),
            gapDp = gutter,
            scrolls = false,
        )
    }
}

internal data class NovaHaloButtonChrome(
    val outerInsetDp: Float,
    val cardPadHDp: Float,
    val contentWidthDp: Float,
    val fit: NovaHaloButtonFit,
)

/**
 * Fits one button row into [windowWidthDp].
 * Order when the row is short: gap down to 4 dp, diameter down to 48 dp,
 * then hide the labels, then the card inset from 16 dp to 8 dp and a smaller screen inset.
 * Five buttons need 5 × 48 + 4 × 4 = 256 dp. A 300 dp window reaches that with an 8 dp
 * card inset and a 14 dp screen inset. A 260 dp window has 244 dp left inside the 8 dp
 * card inset, so the gap goes to 1 dp (5 × 48 + 4 × 1 = 244). The row does not scroll,
 * so hang-up stays visible.
 */
internal fun novaHaloButtonChrome(
    windowWidthDp: Float,
    buttonCount: Int,
    primaryCount: Int,
    wide: Boolean = false,
): NovaHaloButtonChrome {
    val count = buttonCount.coerceAtLeast(0)
    val primaries = primaryCount.coerceIn(0, count)
    val gaps = (count - 1).coerceAtLeast(0)
    val needed = NOVA_HALO_BUTTON_MIN_DP * count + NOVA_HALO_ROW_GUTTER_DP * gaps
    val fullOuter = NOVA_HALO_STAGE_HORIZONTAL_INSET_DP
    val fullPad = NOVA_HALO_CARD_PAD_H_DP
    val fullContent = novaHaloChromeContentDp(windowWidthDp, fullOuter, fullPad, wide)
    val fullFit = novaHaloFitButtons(fullContent, count, primaries)
    if (count == 0 || fullContent + 0.05f >= needed) {
        return NovaHaloButtonChrome(
            outerInsetDp = fullOuter,
            cardPadHDp = fullPad,
            contentWidthDp = fullContent,
            fit = fullFit.copy(scrolls = false),
        )
    }
    val tightPad = NOVA_HALO_CARD_PAD_H_MIN_DP
    val rawOuter = (windowWidthDp - needed - NOVA_HALO_BOTH_EDGES * tightPad) / NOVA_HALO_BOTH_EDGES
    val tightOuter = rawOuter.coerceIn(0f, fullOuter)
    val tightContent = novaHaloChromeContentDp(windowWidthDp, tightOuter, tightPad, wide)
    val tightFit = novaHaloFitButtons(tightContent, count, primaries).copy(
        scrolls = false,
        hideLabels = true,
    )
    return NovaHaloButtonChrome(
        outerInsetDp = tightOuter,
        cardPadHDp = tightPad,
        contentWidthDp = tightContent,
        fit = tightFit,
    )
}

/** Insets and shown buttons of the video/group glass bar ([NovaHaloFixedControlRow]). */
internal data class NovaHaloVideoBarLayout(
    /** Buttons that are drawn: all of them, or all but the droppable one (reactions). */
    val shownCount: Int,
    /** True when the droppable button (reactions) is left out. */
    val droppedExtra: Boolean,
    val outerInsetDp: Float,
    val cardPadHDp: Float,
    val contentWidthDp: Float,
    val hideLabels: Boolean,
    /** Row width in whole pixels; set by [novaHaloVideoBarLayoutPx], which the drawn bar uses. */
    val contentWidthPx: Int? = null,
)

/**
 * Video and group bar only; the ringing and audio cards keep [novaHaloButtonChrome].
 * Each button has an equal slot and needs 48 dp + 4 dp of it (circle and gap, see [novaHaloFixedRow]).
 * Order when the bar is short:
 * 1. all buttons inside the 16 dp card inset with labels, if every slot holds 48 + 4 dp;
 * 2. otherwise the droppable button (reactions) goes and the rest is checked the same way;
 * 3. only then, as a last resort, the labels hide and the card inset shrinks towards 8 dp, then the screen inset.
 */
internal fun novaHaloVideoBarLayout(
    windowWidthDp: Float,
    buttonCount: Int,
    hasDroppable: Boolean,
    wide: Boolean = false,
): NovaHaloVideoBarLayout {
    val count = buttonCount.coerceAtLeast(0)
    val canDrop = hasDroppable && count > 1
    val fullOuter = NOVA_HALO_STAGE_HORIZONTAL_INSET_DP
    val fullPad = NOVA_HALO_CARD_PAD_H_DP
    val fullContent = novaHaloChromeContentDp(windowWidthDp, fullOuter, fullPad, wide)
    if (count == 0 || novaHaloVideoBarFits(fullContent, count)) {
        return NovaHaloVideoBarLayout(count, false, fullOuter, fullPad, fullContent, hideLabels = false)
    }
    val shown = if (canDrop) count - 1 else count
    if (canDrop && novaHaloVideoBarFits(fullContent, shown)) {
        return NovaHaloVideoBarLayout(shown, true, fullOuter, fullPad, fullContent, hideLabels = false)
    }
    // Last resort: the card inset shrinks only as far as needed (16 → 8 dp), then the screen inset.
    val needed = novaHaloVideoBarSlotDp() * shown
    val column = windowWidthDp - NOVA_HALO_BOTH_EDGES * fullOuter
    val tightPad = ((column - needed) / NOVA_HALO_BOTH_EDGES).coerceIn(NOVA_HALO_CARD_PAD_H_MIN_DP, fullPad)
    val rawOuter = (windowWidthDp - needed - NOVA_HALO_BOTH_EDGES * tightPad) / NOVA_HALO_BOTH_EDGES
    val tightOuter = rawOuter.coerceIn(0f, fullOuter)
    val tightContent = novaHaloChromeContentDp(windowWidthDp, tightOuter, tightPad, wide)
    return NovaHaloVideoBarLayout(shown, canDrop, tightOuter, tightPad, tightContent, hideLabels = true)
}

/**
 * Same order as [novaHaloVideoBarLayout], decided in whole pixels exactly as the bar draws them
 * ([novaHaloSlotWidthsPx], [novaHaloSlotCirclePx]): a layout keeps all buttons with labels only when its
 * narrowest pixel slot holds a 48 dp circle plus a 4 dp gap (gap rounded up), so the circle never falls back
 * under the 4 dp gap while labels show. Insets in the result are px / density, so roundToPx gives the same pixels.
 */
internal fun novaHaloVideoBarLayoutPx(
    windowWidthPx: Int,
    density: Float,
    buttonCount: Int,
    hasDroppable: Boolean,
    wide: Boolean = false,
): NovaHaloVideoBarLayout {
    val d = density.coerceAtLeast(NOVA_HALO_MIN_DENSITY)
    val window = windowWidthPx.coerceAtLeast(0)
    val count = buttonCount.coerceAtLeast(0)
    val canDrop = hasDroppable && count > 1
    val fullOuter = (NOVA_HALO_STAGE_HORIZONTAL_INSET_DP * d).roundToInt()
    val fullPad = (NOVA_HALO_CARD_PAD_H_DP * d).roundToInt()
    val cardMax = if (wide) (NOVA_HALO_CARD_MAX_WIDTH_DP * d).roundToInt() else Int.MAX_VALUE
    fun content(outer: Int, pad: Int): Int =
        (minOf((window - 2 * outer).coerceAtLeast(0), cardMax) - 2 * pad).coerceAtLeast(0)
    fun layout(shown: Int, dropped: Boolean, outer: Int, pad: Int, hide: Boolean): NovaHaloVideoBarLayout {
        val px = content(outer, pad)
        return NovaHaloVideoBarLayout(shown, dropped, outer / d, pad / d, px / d, hide, px)
    }
    val fullContent = content(fullOuter, fullPad)
    if (count == 0 || novaHaloVideoBarFitsPx(fullContent, count, d)) {
        return layout(count, false, fullOuter, fullPad, hide = false)
    }
    val shown = if (canDrop) count - 1 else count
    if (canDrop && novaHaloVideoBarFitsPx(fullContent, shown, d)) {
        return layout(shown, true, fullOuter, fullPad, hide = false)
    }
    // Last resort: labels hide, the card inset shrinks only as far as needed (16 → 8 dp), then the screen inset.
    val needed = novaHaloVideoBarSlotPx(d) * shown
    val minPad = (NOVA_HALO_CARD_PAD_H_MIN_DP * d).roundToInt()
    val column = minOf((window - 2 * fullOuter).coerceAtLeast(0), cardMax)
    val pad = ((column - needed) / 2).coerceIn(minPad, fullPad)
    val outer = ((window - needed - 2 * pad) / 2).coerceIn(0, fullOuter)
    return layout(shown, canDrop, outer, pad, hide = true)
}

/** Pixels one video-bar slot needs: a 48 dp circle plus a 4 dp gap rounded up, as in [novaHaloSlotCirclePx]. */
internal fun novaHaloVideoBarSlotPx(density: Float): Int {
    val d = density.coerceAtLeast(NOVA_HALO_MIN_DENSITY)
    val gap = ceil(NOVA_HALO_ROW_GUTTER_DP * d - NOVA_HALO_PX_EPSILON).toInt()
    return (NOVA_HALO_BUTTON_FLOOR_DP * d).roundToInt() + gap
}

/** True when the narrowest of [buttonCount] whole-pixel slots of [contentWidthPx] holds [novaHaloVideoBarSlotPx]. */
internal fun novaHaloVideoBarFitsPx(contentWidthPx: Int, buttonCount: Int, density: Float): Boolean =
    buttonCount <= 0 || contentWidthPx.coerceAtLeast(0) / buttonCount >= novaHaloVideoBarSlotPx(density)

internal const val NOVA_HALO_MIN_DENSITY = 0.1f
internal const val NOVA_HALO_PX_EPSILON = 0.001f

/** True when [buttonCount] equal slots of at least 48 dp circle + 4 dp gap fit into [contentWidthDp]. */
internal fun novaHaloVideoBarFits(contentWidthDp: Float, buttonCount: Int): Boolean =
    buttonCount <= 0 || contentWidthDp + NOVA_HALO_FIT_TOLERANCE_DP >= novaHaloVideoBarSlotDp() * buttonCount

private fun novaHaloVideoBarSlotDp(): Float = NOVA_HALO_BUTTON_FLOOR_DP + NOVA_HALO_ROW_GUTTER_DP

private const val NOVA_HALO_FIT_TOLERANCE_DP = 0.05f

private fun novaHaloChromeContentDp(
    windowWidthDp: Float,
    outerInsetDp: Float,
    cardPadHDp: Float,
    wide: Boolean,
): Float {
    val column = (windowWidthDp - NOVA_HALO_BOTH_EDGES * outerInsetDp).coerceAtLeast(0f)
    val card = if (wide) min(column, NOVA_HALO_CARD_MAX_WIDTH_DP) else column
    return (card - NOVA_HALO_BOTH_EDGES * cardPadHDp).coerceAtLeast(0f)
}

/**
 * Guest, external, classification and the CBR line stay in the block.
 * [compactName] is the one-line name, used only when the two-line block does not fit
 * after the circle has already shrunk. [drawnDp] always includes [securityDp].
 */
internal data class NovaHaloIdentityChoice(
    val compactName: Boolean,
    val securityDp: Float,
    val drawnDp: Float,
)

internal fun novaHaloChooseIdentity(
    fullBlockDp: Float,
    compactBlockDp: Float,
    securityDp: Float,
    textLimitDp: Float,
): NovaHaloIdentityChoice {
    val security = securityDp.coerceAtLeast(0f)
    val full = fullBlockDp.coerceAtLeast(security)
    val compact = compactBlockDp.coerceAtLeast(security)
    val useCompact = textLimitDp + 0.5f < full
    return NovaHaloIdentityChoice(
        compactName = useCompact,
        securityDp = security,
        drawnDp = if (useCompact) compact else full,
    )
}

/**
 * Top of the name block in the same coordinates as [cardTopDp].
 * The block ends at least 16 dp above the card, so the security lines stay clear of it.
 * A short stage moves the block up. The circle is omitted by the caller when that overlaps it.
 */
internal fun novaHaloIdentityNameTopDp(
    preferredNameTopDp: Float,
    titleHeightDp: Float,
    cardTopDp: Float,
): Float {
    val clearTop = cardTopDp - NOVA_HALO_STATUS_TO_CARD_DP - titleHeightDp.coerceAtLeast(0f)
    return min(preferredNameTopDp, clearTop)
}

/** Ongoing one-to-one audio keeps the Design D card. Video and group calls keep the 58761 row. */
internal fun novaHaloOngoingUsesDesignD(audioOnly: Boolean, groupCall: Boolean): Boolean =
    audioOnly && !groupCall

/**
 * A 1:1 call that has already been on video stays there when both cameras go off.
 * A call that never showed video, and a group with no live video, keep the audio path.
 */
internal fun novaHaloOngoingAudioOnly(
    groupCall: Boolean,
    anyLiveVideo: Boolean,
    videoLatched: Boolean,
): Boolean = !anyLiveVideo && (groupCall || !videoLatched)

internal enum class NovaHaloOneToOneVideoAction {
    Mute,
    Camera,
    Switch,
    Speaker,
    HangUp,
}

internal data class NovaHaloOneToOneVideoSlot(
    val action: NovaHaloOneToOneVideoAction,
    val enabled: Boolean,
)

/**
 * Five slots for a 1:1 video call: mute, camera, switch, speaker, hang up.
 * Switch stays in place when the self camera is off, and is then disabled.
 */
internal fun novaHaloOneToOneVideoSlots(selfCameraOn: Boolean): List<NovaHaloOneToOneVideoSlot> = listOf(
    NovaHaloOneToOneVideoSlot(NovaHaloOneToOneVideoAction.Mute, enabled = true),
    NovaHaloOneToOneVideoSlot(NovaHaloOneToOneVideoAction.Camera, enabled = true),
    NovaHaloOneToOneVideoSlot(NovaHaloOneToOneVideoAction.Switch, enabled = selfCameraOn),
    NovaHaloOneToOneVideoSlot(NovaHaloOneToOneVideoAction.Speaker, enabled = true),
    NovaHaloOneToOneVideoSlot(NovaHaloOneToOneVideoAction.HangUp, enabled = true),
)

private const val NOVA_HALO_FIVE_BUTTON_COUNT = 5

/** Shrinks a row into [room] and keeps every circle at least [floor]. */
private fun novaHaloScaleButtons(
    room: Float,
    regulars: Int,
    primaries: Int,
    ratio: Float,
    floor: Float,
): Pair<Float, Float> {
    val slots = regulars + ratio * primaries
    var regular = if (slots <= 0f) floor else room / slots
    var primary = regular * ratio
    if (regular < floor) {
        regular = floor
        primary = if (primaries > 0) (room - regular * regulars) / primaries else regular
    }
    if (primary < floor) {
        primary = floor
        regular = if (regulars > 0) (room - primary * primaries) / regulars else primary
    }
    return Pair(regular, primary)
}
