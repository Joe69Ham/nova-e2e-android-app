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

/** Accept stays green (theme positive) and translucent, with the same light rim. */
@Composable
fun glassAcceptCallButtonColors(): WireButtonColors {
    val scheme = colorsScheme()
    return wirePrimaryButtonColors().copy(
        positive = scheme.positive.copy(alpha = 0.88f),
        onPositive = scheme.onPositive,
        positiveOutline = CallGlassBorder,
        positiveRipple = Color.White,
    )
}

/** Hang up and decline stay red (theme error) and translucent, with the same light rim. */
@Composable
fun glassHangUpCallButtonColors(): WireButtonColors {
    val scheme = colorsScheme()
    return wirePrimaryButtonColors().copy(
        error = scheme.error.copy(alpha = 0.88f),
        onError = scheme.onError,
        errorOutline = CallGlassBorder,
        errorRipple = Color.White,
    )
}
