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
package com.wire.android.navigation

import androidx.navigation3.runtime.NavKey
import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.kalium.logic.data.id.ConversationId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Open conversation ids of the activity host that currently owns this register.
 *
 * Only ids are kept, not routes or their arguments. A second host cannot replace the owner's
 * ids; [detach] clears them only for the owner. Updated on the main thread during composition.
 */
@SingleIn(AppScope::class)
class OpenConversationRoutes @Inject constructor() {
    private var owner: Any? = null
    private var openIds: Set<Pair<String, String>> = emptySet()

    fun attach(host: Any, keys: Iterable<NavKey>) {
        if (owner != null && owner !== host) return
        owner = host
        openIds = keys.mapNotNull { key ->
            val route = key as? ConversationRoute ?: return@mapNotNull null
            route.conversationId.value to route.conversationId.domain
        }.toSet()
    }

    fun detach(host: Any) {
        if (owner !== host) return
        owner = null
        openIds = emptySet()
    }

    fun contains(conversationId: ConversationId): Boolean =
        (conversationId.value to conversationId.domain) in openIds
}
