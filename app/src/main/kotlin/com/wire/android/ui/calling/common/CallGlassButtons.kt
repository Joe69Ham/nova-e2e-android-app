/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.wire.android.ui.common.button.WireButtonColors
import com.wire.android.ui.common.button.wirePrimaryButtonColors
import com.wire.android.ui.common.button.wireSecondaryButtonColors
import com.wire.android.ui.common.colorsScheme

/** Fine light rim used on the round call buttons. Matches Nova silver on black. */
val CallGlassBorder = Color.White.copy(alpha = 0.58f)

val CallGlassBorderWidth = 1.dp

/**
 * Fill strength for accept / decline / hang-up. Neutral controls use 0.16 of primary;
 * action fills are a step stronger so the tint reads as green or red, still glass.
 */
private const val GLASS_ACTION_FILL_ALPHA = 0.32f

/**
 * Neutral call controls (mute, camera, speaker): translucent fill, light rim.
 * Sits on the Nova dark surface, so the icon stays [colorsScheme].onSurface.
 */
@Composable
fun glassNeutralCallButtonColors(): WireButtonColors {
    val scheme = colorsScheme()
    val fill = scheme.primary.copy(alpha = 0.16f)
    val icon = scheme.onSurface
    val selectedFill = scheme.primary.copy(alpha = 0.90f)
    return wireSecondaryButtonColors().copy(
        enabled = fill,
        onEnabled = icon,
        enabledOutline = CallGlassBorder,
        focused = fill,
        focusedOutline = CallGlassBorder,
        enabledRipple = icon,
        disabled = scheme.primary.copy(alpha = 0.08f),
        onDisabled = icon.copy(alpha = 0.38f),
        disabledOutline = CallGlassBorder.copy(alpha = 0.28f),
        disabledRipple = icon,
        selected = selectedFill,
        onSelected = scheme.onPrimary,
        selectedOutline = CallGlassBorder,
        selectedRipple = icon,
    )
}

/**
 * Accept: green-tinted glass (same light rim as the other call buttons).
 * White icon keeps WCAG contrast on the dark call backdrop.
 */
@Composable
fun glassAcceptCallButtonColors(): WireButtonColors {
    val scheme = colorsScheme()
    val fill = scheme.positive.copy(alpha = GLASS_ACTION_FILL_ALPHA)
    val icon = Color.White
    return wirePrimaryButtonColors().copy(
        positive = fill,
        onPositive = icon,
        positiveOutline = CallGlassBorder,
        positiveRipple = icon,
    )
}

/**
 * Hang up and decline: red-tinted glass (same light rim as the other call buttons).
 * White icon keeps WCAG contrast on the dark call backdrop. Used for incoming
 * decline, outgoing hang-up, and hang-up on the ongoing call.
 */
@Composable
fun glassHangUpCallButtonColors(): WireButtonColors {
    val scheme = colorsScheme()
    val fill = scheme.error.copy(alpha = GLASS_ACTION_FILL_ALPHA)
    val icon = Color.White
    return wirePrimaryButtonColors().copy(
        error = fill,
        onError = icon,
        errorOutline = CallGlassBorder,
        errorRipple = icon,
    )
}
