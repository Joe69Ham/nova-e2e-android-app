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
package com.wire.android.ui.home.conversations.messages

import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.navigation.WireRoute

/**
 * A search hit replaces the conversation entry but keeps the same conversation on the stack.
 * Playback stops only when that conversation itself is gone.
 */
internal fun conversationStillOnStack(
    conversationId: ConversationId,
    routes: List<WireRoute>,
): Boolean = routes.any { route ->
    route is ConversationRoute &&
        route.conversationId.value == conversationId.value &&
        route.conversationId.domain == conversationId.domain
}
