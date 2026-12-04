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

import kotlin.math.min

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
): Float {
    if (viewHeightDp <= 0f) return 0f
    val open = (viewHeightDp - topChromeDp - bottomChromeDp - wordmarkDp).coerceAtLeast(0f)
    val lead = NOVA_HALO_CIRCLE_PAD_DP + NOVA_HALO_CIRCLE_TO_NAME_DP
    val reserved = lead + novaHaloIdentityFloorDp(fontScale) + NOVA_HALO_STATUS_TO_CARD_DP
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
 * Self camera before the call is connected.
 * Only an outgoing video call may start it. Incoming (ringing, or accepted before
 * the media is up) stays false, so that path never opens the camera.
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
 * Ongoing self tile. The camera preview view is built only after the call is established.
 * Accepting an incoming call opens the ongoing screen before the media connects, and
 * that window must not open the camera. The outgoing preview is a different path:
 * [novaHaloMayStartSelfPreview].
 */
internal fun novaHaloMayStartEstablishedSelfPreview(established: Boolean, cameraOn: Boolean): Boolean =
    established && cameraOn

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
 * The gap shrinks down to 4 dp, then the diameters shrink down to 44 dp.
 * Below that the labels are hidden and the circles shrink further so the row,
 * including hang-up at the end, stays on screen. A width of 0 still reports
 * the 48 dp floor and scrolls, because nothing can be shown.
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
            regularDp = NOVA_HALO_BUTTON_MIN_DP,
            primaryDp = NOVA_HALO_BUTTON_MIN_DP,
            gapDp = gutter,
            scrolls = true,
            hideLabels = true,
        )
        gaps == 0 && contentWidthDp < floor -> NovaHaloButtonFit(
            regularDp = contentWidthDp,
            primaryDp = contentWidthDp,
            gapDp = 0f,
            scrolls = false,
            hideLabels = true,
        )
        gaps == 0 -> NovaHaloButtonFit(
            regularDp = min(lone, contentWidthDp),
            primaryDp = min(lone, contentWidthDp),
            gapDp = 0f,
            scrolls = false,
        )
        gapAtDesign >= gutter ->
            NovaHaloButtonFit(designRegular, designPrimary, gapAtDesign, scrolls = false)
        room < minSum -> {
            val gap = if (contentWidthDp >= gutter * gaps) gutter else 0f
            val usable = (contentWidthDp - gap * gaps).coerceAtLeast(0f)
            val size = usable / count.toFloat()
            NovaHaloButtonFit(size, size, gap, scrolls = false, hideLabels = true)
        }
        else -> NovaHaloButtonFit(
            regularDp = scaled.first.coerceAtLeast(floor),
            primaryDp = scaled.second.coerceAtLeast(floor),
            gapDp = gutter,
            scrolls = false,
        )
    }
}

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
