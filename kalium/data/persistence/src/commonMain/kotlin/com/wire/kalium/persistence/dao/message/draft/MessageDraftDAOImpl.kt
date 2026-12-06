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
package com.wire.kalium.persistence.dao.message.draft

import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull

import app.cash.sqldelight.coroutines.asFlow
import com.wire.kalium.persistence.ConversationsQueries
import com.wire.kalium.persistence.MessageDraftsQueries
import com.wire.kalium.persistence.MessagesQueries
import com.wire.kalium.persistence.dao.ConversationIDEntity
import com.wire.kalium.persistence.dao.message.draft.MessageDraftMapper.toDao
import com.wire.kalium.persistence.db.ReadDispatcher
import com.wire.kalium.persistence.db.WriteDispatcher
import com.wire.kalium.persistence.util.mapToList
import com.wire.kalium.persistence.dao.message.ReplacedMessageIds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class MessageDraftDAOImpl internal constructor(
    private val queries: MessageDraftsQueries,
    private val messagesQueries: MessagesQueries,
    private val conversationsQueries: ConversationsQueries,
    private val readDispatcher: ReadDispatcher,
    private val writeDispatcher: WriteDispatcher,
    private val replacedMessageIds: ReplacedMessageIds = ReplacedMessageIds(),
) : MessageDraftDAO {

    override suspend fun upsertMessageDraft(messageDraft: MessageDraftEntity) =
        withContext(writeDispatcher.value) {
            // a reply started before the quoted message was edited still holds its earlier id
            val current = messageDraft.quotedMessageId?.let { quotedId ->
                val currentId = replacedMessageIds.currentId(messageDraft.conversationId, quotedId)
                // only if the edit was stored: an entry left by a rolled-back edit must not replace a valid quote
                val stored = currentId != quotedId &&
                    messagesQueries.getMessage(currentId, messageDraft.conversationId).awaitAsOneOrNull() != null
                if (stored) messageDraft.copy(quotedMessageId = currentId) else messageDraft
            } ?: messageDraft
            val conversationExists = conversationsQueries.selectConversationByQualifiedId(current.conversationId)
                .awaitAsOneOrNull() != null

            if (!conversationExists) {
                return@withContext
            }

            if (current.editMessageId != null) {
                val messageExists = messagesQueries.getMessage(current.editMessageId, current.conversationId)
                    .awaitAsOneOrNull() != null
                if (!messageExists) {
                    return@withContext
                }
            }

            if (current.quotedMessageId != null) {
                val quotedMessageExists = messagesQueries.getMessage(current.quotedMessageId, current.conversationId)
                    .awaitAsOneOrNull() != null
                if (!quotedMessageExists) {
                    return@withContext
                }
            }

            queries.transaction {
                queries.upsertDraft(
                    conversation_id = current.conversationId,
                    text = current.text,
                    edit_message_id = current.editMessageId,
                    quoted_message_id = current.quotedMessageId,
                    mention_list = current.selectedMentionList
                )
                val changes = queries.selectChanges().awaitAsOne()
                if (changes == 0L) {
                    // rollback the transaction if no changes were made so that it doesn't notify other queries about changes if not needed
                    this.rollback()
                }
            }
        }

    override suspend fun getMessageDraft(conversationIDEntity: ConversationIDEntity): MessageDraftEntity? =
        withContext(coroutineContext) {
            queries.getDraft(conversationIDEntity, ::toDao).awaitAsOneOrNull()
        }

    override suspend fun removeMessageDraft(conversationIDEntity: ConversationIDEntity) {
        withContext(writeDispatcher.value) {
            queries.deleteDraft(conversationIDEntity)
        }
    }

    override fun observeMessageDrafts(): Flow<List<MessageDraftEntity>> = queries.getDrafts(::toDao)
        .asFlow()
        .mapToList()
        .flowOn(readDispatcher.value)
}
