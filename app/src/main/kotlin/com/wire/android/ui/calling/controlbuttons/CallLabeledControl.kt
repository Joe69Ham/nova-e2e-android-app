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

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import com.wire.android.R
import com.wire.android.ui.calling.common.CallGlassBorderWidth
import com.wire.android.ui.calling.common.glassNeutralCallButtonColors
import com.wire.android.ui.common.button.WireButtonColors
import com.wire.android.ui.common.button.WireButtonState
import com.wire.android.ui.common.colorsScheme
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireDimensions
import com.wire.android.ui.theme.wireTypography
import com.wire.android.util.ui.PreviewMultipleThemes

/**
 * Circle plus caption as one tap target: one Role.Button, one contentDescription,
 * ripple over the whole cluster. The visible label is hidden from TalkBack.
 */
@Composable
fun CallLabeledControl(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    labelStyle: TextStyle = MaterialTheme.wireTypography.label01,
    content: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
            }
    ) {
        content()
        Text(
            text = label,
            color = colorsScheme().onSurface,
            style = labelStyle,
            modifier = Modifier
                .padding(top = MaterialTheme.wireDimensions.spacing8x)
                .clearAndSetSemantics { },
        )
    }
}

/** Visual-only glass circle. Click handling lives on [CallLabeledControl]. */
@Composable
fun CallGlassIcon(
    @DrawableRes iconResId: Int,
    colors: WireButtonColors,
    state: WireButtonState,
    size: Dp,
    iconSize: Dp,
    modifier: Modifier = Modifier,
) {
    val container = colors.containerColor(state).value
    val content = colors.contentColor(state).value
    val outline = colors.outlineColor(state).value
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .border(CallGlassBorderWidth, outline, CircleShape)
            .background(container, CircleShape),
    ) {
        Icon(
            painter = painterResource(id = iconResId),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(iconSize),
        )
    }
}

@PreviewMultipleThemes
@Composable
fun PreviewCallLabeledControl() = WireTheme {
    CallLabeledControl(
        label = "MICROPHONE",
        contentDescription = "Mute call",
        onClick = { },
    ) {
        CallGlassIcon(
            iconResId = R.drawable.ic_microphone_off,
            colors = glassNeutralCallButtonColors(),
            state = WireButtonState.Default,
            size = dimensions().defaultCallingControlsSize,
            iconSize = dimensions().defaultCallingControlsIconSize,
        )
    }
}
