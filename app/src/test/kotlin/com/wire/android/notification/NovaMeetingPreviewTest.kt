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
package com.wire.android.notification

import android.app.Application
import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import com.wire.android.util.CurrentTimeProvider
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import com.wire.kalium.logic.data.notification.LocalNotification
import com.wire.kalium.logic.data.notification.LocalNotificationMessageAuthor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Instant

/** Nova E2E: ohne Nachrichtenvorschau verraten Termin-Mitteilungen weder Titel noch Organisator */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NovaMeetingPreviewTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val builder = MeetingNotificationBuilder(context, CurrentTimeProvider { Instant.fromEpochMilliseconds(0) })
    private val absage = LocalNotification.Meeting.Cancel(
        eventId = "e1",
        meetingId = QualifiedID("m1", "e2e.novaos.cloud"),
        conversationId = ConversationId("c1", "e2e.novaos.cloud"),
        meetingTitle = "Arzttermin Dr. Chen",
        author = LocalNotificationMessageAuthor(name = "Sarah Miller", imageUri = null),
        time = Instant.fromEpochMilliseconds(1_000),
    )

    private fun Notification.alleTexte(): String =
        listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .joinToString(" ") { extras.getCharSequence(it)?.toString().orEmpty() }

    @Test
    fun `without preview neither meeting title nor organizer is shown`() {
        NovaNotificationPreview.setEnabled(context, false)
        val texte = builder.build(absage, QualifiedID("u1", "e2e.novaos.cloud")).alleTexte()
        assertFalse(texte.contains("Arzttermin"))
        assertFalse(texte.contains("Sarah Miller"))
    }

    @Test
    fun `with preview title and organizer are shown as before`() {
        NovaNotificationPreview.setEnabled(context, true)
        val texte = builder.build(absage, QualifiedID("u1", "e2e.novaos.cloud")).alleTexte()
        assertTrue(texte.contains("Arzttermin"))
        assertTrue(texte.contains("Sarah Miller"))
    }
}
