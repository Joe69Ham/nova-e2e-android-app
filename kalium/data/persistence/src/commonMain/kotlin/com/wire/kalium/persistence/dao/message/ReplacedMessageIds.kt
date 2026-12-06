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
package com.wire.kalium.persistence.dao.message

import com.wire.kalium.persistence.dao.QualifiedIDEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An edit gives a message a new id. Stored rows (quotes, drafts) follow inside the database,
 * but an id that is only held in memory, such as the reply open in the composer, does not.
 * This remembers, for the lifetime of the user database, which earlier id now belongs to which message.
 * After a restart the composer reloads its quote from the draft row, which the database already moved.
 */
internal class ReplacedMessageIds(private val maxEntries: Int = MAX_ENTRIES) {

    private val mutex = Mutex()

    private val current = LinkedHashMap<Pair<QualifiedIDEntity, String>, String>()

    suspend fun onReplaced(conversationId: QualifiedIDEntity, oldId: String, newId: String): Unit = mutex.withLock {
        if (oldId == newId) return@withLock
        // Earlier ids of the same message now point to the newest one (A -> B -> C resolves A to C).
        current.entries.forEach { entry ->
            if (entry.key.first == conversationId && entry.value == oldId) entry.setValue(newId)
        }
        current.remove(conversationId to newId)
        current[conversationId to oldId] = newId
        while (current.size > maxEntries) current.remove(current.keys.first())
    }

    suspend fun currentId(conversationId: QualifiedIDEntity, messageId: String): String = mutex.withLock {
        current[conversationId to messageId] ?: messageId
    }

    private companion object {
        const val MAX_ENTRIES = 2000
    }
}
