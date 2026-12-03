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
import com.wire.kalium.logic.data.user.UserId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Open chats of the activity host that currently owns this register.
 *
 * Each entry is the account id plus the conversation id, not the route or its arguments.
 * A second host cannot replace the owner's ids; [detach] clears them only for the owner.
 * Updated on the main thread during composition, before entry disposal.
 */
@SingleIn(AppScope::class)
class OpenConversationRoutes @Inject constructor() {
    private var owner: Any? = null
    private var openChats: Set<Pair<Pair<String, String>, Pair<String, String>>> = emptySet()

    fun attach(host: Any, keys: Iterable<NavKey>) {
        if (owner != null && owner !== host) return
        owner = host
        openChats = keys.mapNotNull { key ->
            val route = key as? ConversationRoute ?: return@mapNotNull null
            (route.sessionId.value to route.sessionId.domain) to
                (route.conversationId.value to route.conversationId.domain)
        }.toSet()
    }

    fun detach(host: Any) {
        if (owner !== host) return
        owner = null
        openChats = emptySet()
    }

    fun contains(accountId: UserId, conversationId: ConversationId): Boolean =
        (accountId.value to accountId.domain) to (conversationId.value to conversationId.domain) in openChats
}
