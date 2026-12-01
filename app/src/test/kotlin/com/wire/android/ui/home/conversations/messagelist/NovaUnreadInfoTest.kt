/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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
package com.wire.android.ui.home.conversations.messagelist

import com.wire.android.ui.home.conversations.mock.mockMessageWithText
import com.wire.android.ui.home.conversations.model.MessageSource
import com.wire.android.ui.home.conversations.model.MessageTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Instant

class NovaUnreadInfoTest {

    private fun message(seconds: Long, source: MessageSource = MessageSource.OtherUser) = mockMessageWithText.copy(
        header = mockMessageWithText.header.copy(messageTime = MessageTime(Instant.fromEpochSeconds(seconds))),
        source = source,
    )

    @Test
    fun givenNoReadDate_thenNothingUnread() {
        assertEquals(NovaUnreadInfo(0, null), novaUnreadInfo(listOf(message(10)), null))
    }

    @Test
    fun givenNewerMessagesFromOthers_thenCountAndOldestUnreadIndex() {
        // Index 0 = neueste Nachricht (umgekehrte Liste).
        val messages = listOf(message(50), message(40), message(30), message(20), message(10))
        assertEquals(NovaUnreadInfo(3, 2), novaUnreadInfo(messages, Instant.fromEpochSeconds(25)))
    }

    @Test
    fun givenOwnMessages_thenTheyAreNotCounted() {
        val messages = listOf(message(50), message(40, MessageSource.Self), message(30), message(20))
        assertEquals(NovaUnreadInfo(2, 2), novaUnreadInfo(messages, Instant.fromEpochSeconds(25)))
    }

    @Test
    fun givenEverythingRead_thenNothingUnread() {
        val messages = listOf(message(20), message(10))
        assertEquals(NovaUnreadInfo(0, null), novaUnreadInfo(messages, Instant.fromEpochSeconds(20)))
    }
}
