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

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.wire.android.R
import com.wire.android.ui.theme.Accent

/**
 * Nova E2E: Profilfarben der Web-App (Joe, 14.11.2026; novae2e.less `--nova-profile-*`, User.ts `ACCENT_COLOR`):
 * fünf Töne der Silberwelt statt der Wire-Farben, Reihenfolge wie im Web-Auswahlfeld, Lila bietet das Web nicht an.
 * Mit [USE_WEB_PROFILE_COLORS] = false wieder die Wire-Profilfarben (abgeschaltet, nicht gelöscht).
 */
object NovaProfileColors {
    const val USE_WEB_PROFILE_COLORS = true

    /** Platin, Silber, Champagner, Titan, Graphit */
    val order: List<Accent> = listOf(Accent.Petrol, Accent.Blue, Accent.Amber, Accent.Red, Accent.Green)

    fun color(accent: Accent): Color? = when (accent) {
        Accent.Petrol -> Color(0xFFEEF1F4) // --nova-profile-platin
        Accent.Blue -> Color(0xFFC4CBD2) // --nova-profile-silber
        Accent.Amber -> Color(0xFFDCCAA6) // --nova-profile-champagner
        Accent.Red -> Color(0xFF9C9A94) // --nova-profile-titan
        Accent.Green -> Color(0xFF6F777F) // --nova-profile-graphit
        else -> null
    }

    @StringRes
    fun nameRes(accent: Accent): Int? = when (accent) {
        Accent.Petrol -> R.string.nova_accent_platinum
        Accent.Blue -> R.string.nova_accent_silver
        Accent.Amber -> R.string.nova_accent_champagne
        Accent.Red -> R.string.nova_accent_titanium
        Accent.Green -> R.string.nova_accent_graphite
        else -> null
    }
}
