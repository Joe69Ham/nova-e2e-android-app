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

package com.wire.android.ui.calling.controlbuttons

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.wire.android.R
import com.wire.android.ui.calling.common.CallGlassBorderWidth
import com.wire.android.ui.calling.common.glassAcceptCallButtonColors
import com.wire.android.ui.common.button.WireButtonState
import com.wire.android.ui.common.button.WirePrimaryIconButton
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireTypography
import com.wire.android.util.ui.PreviewMultipleThemes

@Composable
fun AcceptButton(
    buttonClicked: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = dimensions().bigCallingControlsSize,
    iconSize: Dp = dimensions().bigCallingAcceptButtonIconSize,
    label: String? = null,
    labelStyle: TextStyle = MaterialTheme.wireTypography.body03,
) {
    val side = size.coerceAtLeast(MIN_CALL_BUTTON_DP.dp)
    val colors = glassAcceptCallButtonColors()
    if (label == null) {
        WirePrimaryIconButton(
            iconResource = R.drawable.ic_call_accept,
            contentDescription = R.string.content_description_calling_accept_call,
            state = WireButtonState.Positive,
            shape = CircleShape,
            colors = colors,
            borderWidth = CallGlassBorderWidth,
            minSize = DpSize(side, side),
            minClickableSize = DpSize(side, side),
            iconSize = iconSize,
            onButtonClicked = buttonClicked,
            modifier = modifier,
        )
    } else {
        CallLabeledControl(
            label = label,
            contentDescription = stringResource(R.string.content_description_calling_accept_call),
            onClick = buttonClicked,
            modifier = modifier,
            labelStyle = labelStyle,
        ) {
            CallGlassIcon(
                iconResId = R.drawable.ic_call_accept,
                colors = colors,
                state = WireButtonState.Positive,
                size = side,
                iconSize = iconSize,
            )
        }
    }
}

private const val MIN_CALL_BUTTON_DP = 48

@PreviewMultipleThemes
@Composable
fun PreviewAcceptButton() = WireTheme {
    AcceptButton(buttonClicked = { })
}

@PreviewMultipleThemes
@Composable
fun PreviewAcceptButtonWithLabel() = WireTheme {
    AcceptButton(
        buttonClicked = { },
        label = "Accept",
    )
}
