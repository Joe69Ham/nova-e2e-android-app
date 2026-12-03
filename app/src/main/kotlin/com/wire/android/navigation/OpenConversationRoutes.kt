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
 * The activity's live Navigation 3 back stack.
 *
 * [attach] stores the list the navigator mutates. [contains] therefore sees a conversation that
 * was just pushed back, including when a search hit replaces the chat entry in the same update.
 */
@SingleIn(AppScope::class)
class OpenConversationRoutes @Inject constructor() {
    @Volatile
    private var backStack: List<NavKey> = emptyList()

    fun attach(backStack: List<NavKey>) {
        this.backStack = backStack
    }

    fun contains(conversationId: ConversationId): Boolean =
        backStack.toList().any { key ->
            val route = key as? ConversationRoute ?: return@any false
            route.conversationId.value == conversationId.value &&
                route.conversationId.domain == conversationId.domain
        }
}
