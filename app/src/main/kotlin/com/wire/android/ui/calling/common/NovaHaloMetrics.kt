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
 * On a short view the center leaves the 36% band. The 16 dp gap wins: the circle shrinks,
 * down to nothing, and then the text block is capped. The returned gap is never under 16 dp.
 */
internal fun novaHaloPlaceCircle(
    viewWidthDp: Float,
    viewHeightDp: Float,
    wide: Boolean,
    textBelowCircleDp: Float,
    cardTopDp: Float,
    topLimitDp: Float = 0f,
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
    val wanted = viewHeightDp * NOVA_HALO_CIRCLE_CENTER_FRACTION
    if (high >= low) {
        val center = wanted.coerceIn(low, high)
        val gap = cardTopDp - (center + natural / 2f + tail)
        return placement(viewHeightDp, natural, center, gap, text)
    }
    if (ceiling >= floorTop) {
        val diameter = min(natural, ceiling - floorTop)
        val center = floorTop + diameter / 2f
        val gap = cardTopDp - (center + diameter / 2f + tail)
        return placement(viewHeightDp, diameter, center, gap, text)
    }
    // Even a point-sized circle leaves the text across the card. Draw no circle and
    // keep only the text that still ends 16 dp above the card.
    val center = floorTop
    val nameTop = center + NOVA_HALO_CIRCLE_TO_NAME_DP
    val textLimit = (cardTopDp - NOVA_HALO_STATUS_TO_CARD_DP - nameTop).coerceAtLeast(0f)
    return placement(viewHeightDp, 0f, center, NOVA_HALO_STATUS_TO_CARD_DP, textLimit)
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
)

/**
 * One row of buttons. Five buttons start at the compact sizes (64 / 76).
 * The gap shrinks down to 4 dp before the diameters shrink. Nothing goes under 48 dp.
 * If 48 dp and a 4 dp gap still do not fit, [scrolls] is true and the row scrolls.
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
    val room = contentWidthDp - NOVA_HALO_ROW_GUTTER_DP * gaps
    val minSum = NOVA_HALO_BUTTON_MIN_DP * count
    val scaled = novaHaloScaleButtons(room, regulars, primaries, designPrimary / designRegular)
    val lone = if (primaries > 0) designPrimary else designRegular
    val loneSize = min(lone, contentWidthDp).coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP)
    return when {
        count == 0 -> NovaHaloButtonFit(0f, 0f, 0f, scrolls = false)
        gaps == 0 -> NovaHaloButtonFit(loneSize, loneSize, 0f, scrolls = contentWidthDp < NOVA_HALO_BUTTON_MIN_DP)
        gapAtDesign >= NOVA_HALO_ROW_GUTTER_DP ->
            NovaHaloButtonFit(designRegular, designPrimary, gapAtDesign, scrolls = false)
        room < minSum -> NovaHaloButtonFit(
            regularDp = NOVA_HALO_BUTTON_MIN_DP,
            primaryDp = NOVA_HALO_BUTTON_MIN_DP,
            gapDp = NOVA_HALO_ROW_GUTTER_DP,
            scrolls = true,
        )
        else -> NovaHaloButtonFit(
            regularDp = scaled.first.coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP),
            primaryDp = scaled.second.coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP),
            gapDp = NOVA_HALO_ROW_GUTTER_DP,
            scrolls = false,
        )
    }
}

private const val NOVA_HALO_FIVE_BUTTON_COUNT = 5

/** Shrinks a row into [room] and keeps every circle at least 48 dp. */
private fun novaHaloScaleButtons(
    room: Float,
    regulars: Int,
    primaries: Int,
    ratio: Float,
): Pair<Float, Float> {
    val slots = regulars + ratio * primaries
    var regular = if (slots <= 0f) NOVA_HALO_BUTTON_MIN_DP else room / slots
    var primary = regular * ratio
    if (regular < NOVA_HALO_BUTTON_MIN_DP) {
        regular = NOVA_HALO_BUTTON_MIN_DP
        primary = if (primaries > 0) (room - regular * regulars) / primaries else regular
    }
    if (primary < NOVA_HALO_BUTTON_MIN_DP) {
        primary = NOVA_HALO_BUTTON_MIN_DP
        regular = if (regulars > 0) (room - primary * primaries) / regulars else primary
    }
    return Pair(regular, primary)
}
