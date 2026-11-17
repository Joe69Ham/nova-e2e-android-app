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
package com.wire.android.ui.home.conversations.model

import android.content.res.Resources
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

/** Nova E2E (Joe, gleich wie iOS): Standort kopieren = Koordinaten als Text, Punkt als Dezimaltrenner */
class NovaLocationCopyTest {

    @Test
    fun `copying a location yields coordinates with six decimals`() {
        val standort = UIMessageContent.Location(latitude = 48.137154f, longitude = 11.576124f, name = "")
        assertEquals("48.137154, 11.576124", standort.textToCopy(mockk<Resources>()))
    }

    @Test
    fun `copying uses a dot even when the default locale uses a comma`() {
        val vorher = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val standort = UIMessageContent.Location(latitude = 48.137154f, longitude = 11.576124f, name = "")
            assertEquals("48.137154, 11.576124", standort.textToCopy(mockk<Resources>()))
        } finally {
            Locale.setDefault(vorher)
        }
    }
}
