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
package com.wire.kalium.logic.sync.receiver.conversation.message

import com.wire.kalium.logic.data.id.ConversationId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class EpochTooOldNoticeLimiterTest {

    private var now = Instant.fromEpochMilliseconds(1_000_000)
    private val limiter = EpochTooOldNoticeLimiter(window = 10.minutes, now = { now })
    private val conversationA = ConversationId("a", "domain")
    private val conversationB = ConversationId("b", "domain")

    @Test
    fun givenSecondLostMessageWithinWindow_whenChecking_thenNoSecondNotice() = runTest {
        assertEquals(true, limiter.shouldNotify(conversationA))
        now += 9.minutes
        assertEquals(false, limiter.shouldNotify(conversationA))
    }

    @Test
    fun givenWindowPassed_whenChecking_thenNotifyAgain() = runTest {
        assertEquals(true, limiter.shouldNotify(conversationA))
        now += 10.minutes
        assertEquals(true, limiter.shouldNotify(conversationA))
    }

    @Test
    fun givenOtherConversation_whenChecking_thenNotifiedIndependently() = runTest {
        assertEquals(true, limiter.shouldNotify(conversationA))
        assertEquals(true, limiter.shouldNotify(conversationB))
    }
}
