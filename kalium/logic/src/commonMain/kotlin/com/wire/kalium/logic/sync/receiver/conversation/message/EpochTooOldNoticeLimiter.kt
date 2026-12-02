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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Nova E2E (02.12.2026, Wire-Vergleich Nr. 7): limits the "message could not be decrypted" notice for messages from a
 * too old MLS epoch to one per conversation and [window], so a peer stuck in an old epoch does not flood the chat.
 * In memory only: after a process restart the next lost message shows one notice again.
 */
internal class EpochTooOldNoticeLimiter(
    private val window: Duration = DEFAULT_WINDOW,
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val lastNotice = mutableMapOf<ConversationId, Instant>()
    private val mutex = Mutex()

    suspend fun shouldNotify(conversationId: ConversationId): Boolean = mutex.withLock {
        val current = now()
        // Grok 02.12.: drop entries whose window has passed, so the map does not grow for the whole session.
        lastNotice.entries.removeAll { current - it.value >= window }
        val last = lastNotice[conversationId]
        if (last != null && current - last < window) return@withLock false
        lastNotice[conversationId] = current
        true
    }

    private companion object {
        val DEFAULT_WINDOW = 10.minutes
    }
}
