/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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
package com.wire.kalium.persistence.dao.conversation

import com.wire.kalium.persistence.dao.message.MessagePreviewEntity
import com.wire.kalium.persistence.dao.message.draft.MessageDraftEntity
import com.wire.kalium.persistence.dao.unread.ConversationUnreadEventEntity

data class ConversationDetailsWithEventsEntity(
    val conversationViewEntity: ConversationViewEntity,
    val lastMessage: MessagePreviewEntity? = null,
    val messageDraft: MessageDraftEntity? = null,
    val unreadEvents: ConversationUnreadEventEntity = ConversationUnreadEventEntity(conversationViewEntity.id, mapOf()),
    val hasNewActivitiesToShow: Boolean = false,
    /**
     * Whether the conversation had a joinable call in the call snapshot this row was paged with. The same snapshot orders
     * the page, so the list order and the Join button cannot disagree.
     */
    val isInJoinableCall: Boolean = false,
)
