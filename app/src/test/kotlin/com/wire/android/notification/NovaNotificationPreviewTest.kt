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

import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.notification.LocalNotification
import com.wire.kalium.logic.data.notification.LocalNotificationMessage
import com.wire.kalium.logic.data.notification.LocalNotificationMessageAuthor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Instant

/** Nova E2E: ohne Vorschau verraten Mitteilungen weder Absender noch Text noch Gruppenname */
class NovaNotificationPreviewTest {

    private val gruppe = LocalNotification.Conversation(
        id = ConversationId("c1", "e2e.novaos.cloud"),
        conversationName = "Familie",
        messages = listOf(
            LocalNotificationMessage.Text(
                messageId = "m1",
                author = LocalNotificationMessageAuthor(name = "Sarah Miller", imageUri = null),
                time = Instant.fromEpochMilliseconds(1_000),
                text = "Geheimer Text"
            )
        ),
        isOneToOneConversation = false,
        isReplyAllowed = true
    )

    @Test
    fun `without preview no sender, no text and no group name reach the notification`() {
        val ergebnis = gruppe.intoNotificationConversation(hideContent = true)

        assertEquals(null, ergebnis.name)
        assertTrue(ergebnis.isOneToOneConversation, "kein Gruppentitel in der Mitteilung")
        assertTrue(ergebnis.messages.all { it is NotificationMessage.Hidden })
        assertTrue(ergebnis.messages.all { it.author == null })
        assertTrue(!ergebnis.toString().contains("Geheimer Text") && !ergebnis.toString().contains("Sarah Miller"))
    }

    @Test
    fun `with preview the content stays as before`() {
        val ergebnis = gruppe.intoNotificationConversation(hideContent = false)

        assertEquals("Familie", ergebnis.name)
        val text = ergebnis.messages.single() as NotificationMessage.Text
        assertEquals("Geheimer Text", text.text)
        assertEquals("Sarah Miller", text.author.name)
    }
}
