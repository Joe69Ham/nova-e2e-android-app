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

package com.wire.kalium.logic.feature.message

import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.message.MessageContent
import com.wire.kalium.logic.data.message.MessageRepository
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.common.functional.map
import com.wire.kalium.logic.util.MessageContentEncoder

internal interface MessageSendingInterceptor {
    suspend fun prepareMessage(originalMessage: Message.Sendable): Either<CoreFailure, Message.Sendable>
}

internal class MessageSendingInterceptorImpl internal constructor(
    private val messageContentEncoder: MessageContentEncoder,
    private val messageRepository: MessageRepository
) : MessageSendingInterceptor {

    override suspend fun prepareMessage(originalMessage: Message.Sendable): Either<CoreFailure, Message.Sendable> {

        if (originalMessage !is Message.Regular) return Either.Right(originalMessage)
        val quotedReference = when (val content = originalMessage.content) {
            is MessageContent.Text -> content.quotedMessageReference
            is MessageContent.Multipart -> content.quotedMessageReference
            else -> null
        } ?: return Either.Right(originalMessage)

        // The quoted message may have been edited (new id) after the reply was started; id and hash come from one read.
        return readCurrentQuotedMessage(originalMessage.conversationId, quotedReference.quotedMessageId)
            .map { persistedMessage ->
                val encodedMessageContent = messageContentEncoder.encodeMessageContent(
                    messageInstant = persistedMessage.date,
                    messageContent = persistedMessage.content
                )
                val currentReference = quotedReference.copy(
                    quotedMessageId = persistedMessage.id,
                    quotedMessageSha256 = encodedMessageContent?.sha256Digest
                )
                when (val content = originalMessage.content) {
                    is MessageContent.Text -> originalMessage.copy(content = content.copy(quotedMessageReference = currentReference))
                    is MessageContent.Multipart ->
                        originalMessage.copy(content = content.copy(quotedMessageReference = currentReference))
                    else -> originalMessage
                }
            }
    }

    /**
     * Follows edits of the quoted message to its current id and reads it. An edit landing between following and reading
     * makes the read miss; then the id just used is followed once more (which also moves the stored reply along).
     */
    private suspend fun readCurrentQuotedMessage(conversationId: ConversationId, quotedId: String): Either<StorageFailure, Message> {
        var id = quotedId
        var read: Either<StorageFailure, Message> = Either.Left(StorageFailure.DataNotFound)
        repeat(MAX_FOLLOW_ATTEMPTS) {
            val currentId = when (val followed = messageRepository.followReplacedMessageId(conversationId, id)) {
                is Either.Left -> return followed
                is Either.Right -> followed.value
            }
            read = messageRepository.getMessageById(conversationId, currentId)
            val missing = read is Either.Left && (read as Either.Left).value is StorageFailure.DataNotFound
            if (!missing) return read
            id = currentId
        }
        return read
    }

    private companion object {
        const val MAX_FOLLOW_ATTEMPTS = 3
    }
}
