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

package com.wire.kalium.logic.data.notification

import com.wire.kalium.persistence.dao.MetadataDAO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer

/**
 * In-memory user metadata table with the same flow semantics as MetadataDAOImpl
 * (distinct values per key). Writes to keys in [failingWrites] throw like a broken database.
 */
internal class FakeMetadataDAO : MetadataDAO {
    val values = MutableStateFlow<Map<String, String>>(emptyMap())
    val failingWrites = mutableSetOf<String>()
    val failingReads = mutableSetOf<String>()

    /** Every successful write, in order: key to value (`null` for a delete). */
    val writes = mutableListOf<Pair<String, String?>>()

    /** Called before every successful write with its key, to record the order across fakes. */
    var onWrite: (String) -> Unit = {}

    /** Fails a write like a broken database when it returns `true` for the key and the new value (`null`: delete). */
    var failWrite: (key: String, value: String?) -> Boolean = { _, _ -> false }

    /** Suspends before a write is applied, so tests can run other work in the middle of a transition. */
    var beforeWrite: suspend (key: String, value: String?) -> Unit = { _, _ -> }

    fun writesOf(key: String): List<String?> = writes.filter { it.first == key }.map { it.second }

    override suspend fun insertValue(value: String, key: String) {
        beforeWrite(key, value)
        if (key in failingWrites || failWrite(key, value)) throw IllegalStateException("write failed")
        onWrite(key)
        writes += key to value
        values.value = values.value + (key to value)
    }

    override suspend fun deleteValue(key: String) {
        beforeWrite(key, null)
        if (key in failingWrites || failWrite(key, null)) throw IllegalStateException("write failed")
        onWrite(key)
        writes += key to null
        values.value = values.value - key
    }

    override fun valueByKeyFlow(key: String): Flow<String?> = values.map { it[key] }.distinctUntilChanged()

    override suspend fun valueByKey(key: String): String? {
        if (key in failingReads) throw IllegalStateException("read failed")
        return values.value[key]
    }

    override suspend fun valuesByKeyRange(fromInclusive: String, untilExclusive: String): Map<String, String> =
        values.value.filterKeys { it >= fromInclusive && it < untilExclusive }

    /** Deletes key by key like [deleteValue], so barriers and failures apply to a clear as well. */
    override suspend fun clear(keysToKeep: List<String>?) {
        values.value.keys.filter { keysToKeep == null || it !in keysToKeep }.forEach { deleteValue(it) }
    }

    override suspend fun <T> putSerializable(key: String, value: T, kSerializer: KSerializer<T>) = error("not used")
    override suspend fun <T> getSerializable(key: String, kSerializer: KSerializer<T>): T? = error("not used")
    override fun <T> observeSerializable(key: String, kSerializer: KSerializer<T>): Flow<T?> = error("not used")
}
