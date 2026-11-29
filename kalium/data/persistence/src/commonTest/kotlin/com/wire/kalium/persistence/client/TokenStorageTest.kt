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

package com.wire.kalium.persistence.client

import com.russhwolf.settings.MapSettings
import com.wire.kalium.persistence.kmmSettings.KaliumPreferencesSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TokenStorageTest {
    private val settings = MapSettings()
    private val tokenStorage = TokenStorageImpl(KaliumPreferencesSettings(settings))

    @Test
    fun aDifferentTokenIncreasesTheGenerationAndTheSameTokenKeepsIt() {
        assertTrue(tokenStorage.saveToken("a", "GCM", "app"))
        val first = tokenStorage.getToken()!!.generation

        assertFalse(tokenStorage.saveToken("a", "GCM", "app"))
        assertEquals(first, tokenStorage.getToken()!!.generation)

        assertTrue(tokenStorage.saveToken("b", "GCM", "app"))
        assertEquals(first + 1, tokenStorage.getToken()!!.generation)
        assertTrue(tokenStorage.saveToken("b", "APNS", "app"))
        assertEquals(first + 2, tokenStorage.getToken()!!.generation)
    }

    @Test
    fun aTokenStoredByAnOlderVersionStartsAtGenerationZero() {
        settings.putString("notification_token", """{"token":"a","transport":"GCM","applicationId":"app"}""")
        assertEquals(0L, tokenStorage.getToken()!!.generation)
        assertFalse(tokenStorage.saveToken("a", "GCM", "app"))
        assertTrue(tokenStorage.saveToken("b", "GCM", "app"))
        assertEquals(1L, tokenStorage.getToken()!!.generation)
    }

    @Test
    fun afterTheStorageWasWipedTheGenerationDoesNotRestartAtOne() {
        tokenStorage.saveToken("a", "GCM", "app")
        settings.clear()
        tokenStorage.saveToken("b", "GCM", "app")
        assertNotEquals(1L, tokenStorage.getToken()!!.generation)
    }
}
