/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.android.ui.nova

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.wire.android.R

/**
 * Nova E2E: Schild und Wortmarke wie in der Web-App (`AppLoader.tsx`, `.nova-loader-brand { display: flex;
 * align-items: center; gap: 14px }`): novae2e-schild-frei 52 × 52, novae2e-wordmark-notag 190 × 48, Originalbilder.
 */
@Composable
fun NovaBrand(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        NovaShield(modifier = Modifier.size(52.dp))
        Image(
            painter = painterResource(id = R.drawable.nova_wortmarke),
            contentDescription = "Nova E2E",
            modifier = Modifier.size(width = 190.dp, height = 48.dp)
        )
    }
}

/** Nova E2E: das Schild der Web-App (novae2e-schild-frei) als Originalbild, ohne Einfärbung. */
@Composable
fun NovaShield(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(id = R.drawable.nova_schild_frei),
        contentDescription = null,
        modifier = modifier
    )
}
