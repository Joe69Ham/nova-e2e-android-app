/*
 * Wire
 * Copyright (C) 2025 Wire Swiss GmbH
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
package com.wire.android.ui.authentication.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.wire.android.ui.nova.NovaJelliesMode
import com.wire.android.ui.nova.NovaJelliesStyle
import com.wire.android.ui.nova.NovaWebJellies
import com.wire.android.ui.theme.WireTheme
import com.wire.android.util.ui.PreviewMultipleThemes

@Composable
fun WireAuthBackgroundLayout(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(color = NovaBackdropColor), // splash is always dark
    ) {
        // Nova E2E: Zeichen-Quallen der Web-App; die eigene Variante NovaJellyfishBackground ist abgeschaltet
        if (NovaJelliesStyle.USE_WEB_JELLIES) {
            NovaWebJellies(mode = NovaJelliesMode.AUTH, modifier = Modifier.fillMaxSize())
        } else {
            NovaJellyfishBackground()
        }
        content()
    }
}

@PreviewMultipleThemes
@Composable
private fun PreviewWireAuthBackgroundLayout() = WireTheme {
    WireAuthBackgroundLayout {}
}
