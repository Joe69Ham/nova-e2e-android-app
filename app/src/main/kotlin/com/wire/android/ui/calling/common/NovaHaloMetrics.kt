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
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.conversation.Conversation
import kotlin.math.min

/** Center of the portrait circle, as a fraction of the full view height (not the safe area). */
internal const val NOVA_HALO_CIRCLE_CENTER_FRACTION = 0.36f

/**
 * Window height for a surface that reaches the bottom of the window.
 * [surfaceHeightPx] is that surface. [originYPx] is its top in the window.
 * An edge-to-edge stage starts at 0, so the window height is the stage height
 * and already includes the status bar.
 */
internal fun novaHaloWindowHeightPx(surfaceHeightPx: Int, originYPx: Int): Int {
    if (surfaceHeightPx <= 0) return 0
    return originYPx.coerceAtLeast(0) + surfaceHeightPx
}

/**
 * Circle center measured from the top of a surface, in pixels.
 *
 * The center in the window is 0.36 × [windowHeightPx]. [windowHeightPx] includes
 * the status bar. [originYPx] is this surface's top in the window, so the same
 * center is used for the ringing, outgoing and ongoing screens.
 * Edge-to-edge content starts at 0. A 640 px window then centers at 230.4 px,
 * not at 0.36 × (window + status bar) − status bar.
 */
internal fun novaHaloCircleCenterPx(windowHeightPx: Int, originYPx: Int): Float {
    if (windowHeightPx <= 0) return 0f
    val origin = originYPx.coerceAtLeast(0).toFloat()
    return windowHeightPx * NOVA_HALO_CIRCLE_CENTER_FRACTION - origin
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
 * 36% of the window, including the status bar, minus this surface's origin.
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

/**
 * Three ringing buttons only for an incoming 1:1 video call whose conversation type is already known.
 * Until then the four buttons stay. Audio and groups keep the four buttons.
 */
internal fun novaHaloIncomingOneToOneVideo(
    isIncomingVideo: Boolean,
    oneToOne: Boolean,
    conversationTypeKnown: Boolean,
): Boolean = conversationTypeKnown && isIncomingVideo && oneToOne

/** The call's own conversation type. Group stays a conference, never a guessed 1:1. */
internal fun Conversation.Type.novaHaloKnownCallType(): ConversationTypeForCall = when (this) {
    Conversation.Type.OneOnOne -> ConversationTypeForCall.OneOnOne
    is Conversation.Type.Group -> ConversationTypeForCall.Conference
    Conversation.Type.Self, Conversation.Type.ConnectionPending -> ConversationTypeForCall.Unknown
}

/**
 * Incoming calls do not send a camera start before the media is up.
 * Outgoing calls (STARTED, then ANSWERED) keep the immediate path.
 */
internal fun novaHaloDeferIncomingCamera(isIncoming: Boolean, status: CallStatus): Boolean = when (status) {
    CallStatus.ESTABLISHED -> false
    CallStatus.INCOMING, CallStatus.STILL_ONGOING -> true
    else -> isIncoming
}

/** Apply a stored incoming wish once, when the call connects and capture has not started. */
internal fun novaHaloShouldStartRequestedCamera(
    isIncoming: Boolean,
    status: CallStatus,
    cameraRequested: Boolean,
    cameraOn: Boolean,
): Boolean = isIncoming && status == CallStatus.ESTABLISHED && cameraRequested && !cameraOn

/**
 * The wish starts only for the call that stored it, and only while the call view is resumed
 * with the keyguard down. ON_PAUSE leaves the view below resumed and already pauses sending.
 */
internal fun novaHaloMayApplyIncomingCamera(
    sameCall: Boolean,
    resumed: Boolean,
    keyguardLocked: Boolean,
    isIncoming: Boolean,
    status: CallStatus,
    cameraRequested: Boolean,
    cameraOn: Boolean,
): Boolean = sameCall && resumed && !keyguardLocked && novaHaloShouldStartRequestedCamera(
    isIncoming = isIncoming,
    status = status,
    cameraRequested = cameraRequested,
    cameraOn = cameraOn,
)

/** STARTED reaches the send path only while that same resumed, unlocked view is up. */
internal fun novaHaloMaySendVideoFeed(
    established: Boolean,
    cameraOn: Boolean,
    resumed: Boolean,
    keyguardLocked: Boolean,
): Boolean = established && cameraOn && resumed && !keyguardLocked

/** The button shows the wish while an incoming call is still connecting, and the real capture after that. */
internal fun novaHaloCameraShown(cameraOn: Boolean, cameraRequested: Boolean, established: Boolean): Boolean =
    cameraOn || (cameraRequested && !established)

/** A self tile may clear a preview only after this tile registered that preview. */
internal fun novaHaloMayClearSelfPreview(registeredByThisTile: Boolean, showSelfCamera: Boolean): Boolean =
    registeredByThisTile && !showSelfCamera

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
            NovaHaloButtonFit(
                regularDp = floor,
                primaryDp = floor,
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
