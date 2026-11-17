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
package com.wire.android.ui.home.messagecomposer.location

import android.location.Address
import android.location.Location
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Nova E2E (0eb59fe „Nichts an Dritte“): Der Google-Standortdienst ist entfernt. LocationPickerHelperFlavor gibt den
 * Standortwunsch deshalb immer an den Weg ohne Google-Dienste weiter. Der frühere Test prüfte noch den Google-Weg
 * (FusedLocationProviderClient) und kompilierte seit 0eb59fe nicht mehr.
 */
class LocationPickerHelperFlavorTest {

    @Test
    fun `getLocation always uses the location path without Google services`() = runTest {
        val helper = mockk<LocationPickerHelper>()
        val adresse = mockk<GeoLocatedAddress>()
        coEvery { helper.getLocationWithoutGms(any(), any()) } coAnswers { firstArg<(GeoLocatedAddress) -> Unit>()(adresse) }
        var erhalten: GeoLocatedAddress? = null

        LocationPickerHelperFlavor(helper).getLocation(onSuccess = { erhalten = it }, onError = {})

        coVerify(exactly = 1) { helper.getLocationWithoutGms(any(), any()) }
        assertEquals(adresse, erhalten)
    }

    @Test
    fun `getLocation forwards errors from the location path without Google services`() = runTest {
        val helper = mockk<LocationPickerHelper>()
        coEvery { helper.getLocationWithoutGms(any(), any()) } coAnswers { secondArg<() -> Unit>()() }
        var fehler = false

        LocationPickerHelperFlavor(helper).getLocation(onSuccess = {}, onError = { fehler = true })

        assertEquals(true, fehler)
    }
}

// Hilfen für GeocoderHelperTest (vorher in dieser Datei definiert)
fun mockLocation(latitude: Double, longitude: Double) = mockk<Location>().let {
    coEvery { it.latitude } returns latitude
    coEvery { it.longitude } returns longitude
    it
}

fun mockAddress(addressFirstLine: String) = mockk<Address>().also {
    coEvery { it.getAddressLine(0) } returns addressFirstLine
}
