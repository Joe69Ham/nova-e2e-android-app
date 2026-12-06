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

package com.wire.android.ui.calling.common

import com.wire.kalium.logic.data.id.ConversationId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Mit Video" on an incoming call: the camera is switched on only once the call is connected (Design D, R9e:
 * an incoming call never starts the camera before it is connected). The incoming screen records the wish here;
 * the call screen that is open when the call is ESTABLISHED takes it once and switches the camera on.
 */
@Singleton
class CameraOnConnectRequests @Inject constructor() {
    private val requests = MutableStateFlow<Set<ConversationId>>(emptySet())

    fun request(conversationId: ConversationId) {
        requests.update { it + conversationId }
    }

    fun cancel(conversationId: ConversationId) {
        requests.update { it - conversationId }
    }

    /** True exactly once per request. */
    fun take(conversationId: ConversationId): Boolean {
        while (true) {
            val current = requests.value
            if (conversationId !in current) return false
            if (requests.compareAndSet(current, current - conversationId)) return true
        }
    }
}
