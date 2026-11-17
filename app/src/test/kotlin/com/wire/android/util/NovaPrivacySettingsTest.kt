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
package com.wire.android.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.wire.android.notification.NovaNotificationPreview
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Nova E2E: Datenschutz-Schalter starten auf einem frischen Gerät AUS und lassen sich umschalten */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NovaPrivacySettingsTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `fresh install has previews and open in maps off`() {
        assertFalse(NovaNotificationPreview.isEnabled(context))
        assertFalse(NovaPrivacySettings.allowsOpenInMaps(context))
    }

    @Test
    fun `switches can be turned on and off again`() {
        NovaPrivacySettings.setAllowsOpenInMaps(context, true)
        assertTrue(NovaPrivacySettings.allowsOpenInMaps(context))
        NovaPrivacySettings.setAllowsOpenInMaps(context, false)
        assertFalse(NovaPrivacySettings.allowsOpenInMaps(context))
    }
}
