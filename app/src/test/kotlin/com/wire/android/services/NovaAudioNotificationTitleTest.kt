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
package com.wire.android.services

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.wire.android.R
import com.wire.android.notification.NovaNotificationPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NovaAudioNotificationTitleTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `without notification preview the sender name is hidden`() {
        NovaNotificationPreview.setEnabled(context, false)
        assertEquals(context.getString(R.string.nova_notification_hidden_title), novaAudioNotificationTitle(context, "Sarah Miller"))
    }

    @Test
    fun `with notification preview the sender name is shown`() {
        NovaNotificationPreview.setEnabled(context, true)
        assertEquals("Sarah Miller", novaAudioNotificationTitle(context, "Sarah Miller"))
    }

    @Test
    fun `no audio playing keeps the empty title`() {
        NovaNotificationPreview.setEnabled(context, false)
        assertNull(novaAudioNotificationTitle(context, null))
    }
}
