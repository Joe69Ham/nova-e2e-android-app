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
package com.wire.kalium.logic.feature.message

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.message.MessageContent
import com.wire.kalium.logic.data.message.MessageRepository
import com.wire.kalium.logic.framework.TestMessage
import com.wire.kalium.logic.util.MessageContentEncoder
import com.wire.kalium.logic.util.shouldFail
import com.wire.kalium.logic.util.shouldSucceed
import dev.mokkery.answering.returns
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class MessageSendingInterceptorTest {

    private val messageRepository = mock<MessageRepository>()
    private val encoder = MessageContentEncoder()
    private val interceptor = MessageSendingInterceptorImpl(encoder, messageRepository)

    private val quoted = TestMessage.TEXT_MESSAGE.copy(id = EDITED_ID, content = MessageContent.Text("edited"))

    private val reply = TestMessage.TEXT_MESSAGE.copy(
        id = "reply",
        content = MessageContent.Text(
            value = "ok",
            quotedMessageReference = MessageContent.QuoteReference(
                quotedMessageId = ORIGINAL_ID,
                quotedMessageSha256 = null,
                isVerified = true
            )
        )
    )

    @Test
    fun givenQuotedMessageWasEditedAfterTheReplyStarted_whenPreparing_thenQuoteUsesTheCurrentIdAndItsHash() = runTest {
        everySuspend { messageRepository.followReplacedMessageId(any(), any()) } returns Either.Right(EDITED_ID)
        everySuspend { messageRepository.getMessageById(any(), any()) } returns Either.Right(quoted)

        val result = interceptor.prepareMessage(reply)

        result.shouldSucceed { prepared ->
            val reference = ((prepared as Message.Regular).content as MessageContent.Text).quotedMessageReference
            assertNotNull(reference)
            assertEquals(EDITED_ID, reference.quotedMessageId)
            val expectedHash = encoder.encodeMessageContent(quoted.date, quoted.content)?.sha256Digest
            assertNotNull(expectedHash)
            assertEquals(expectedHash.toList(), reference.quotedMessageSha256?.toList())
        }
    }

    @Test
    fun givenAnotherEditLandsBetweenFollowingAndReading_whenPreparing_thenTheNewestVersionIsQuoted() = runTest {
        val newest = quoted.copy(id = NEWEST_ID, content = MessageContent.Text("edited again"))
        everySuspend { messageRepository.followReplacedMessageId(any(), ORIGINAL_ID) } returns Either.Right(EDITED_ID)
        everySuspend { messageRepository.followReplacedMessageId(any(), EDITED_ID) } returns Either.Right(NEWEST_ID)
        everySuspend { messageRepository.getMessageById(any(), EDITED_ID) } returns Either.Left(StorageFailure.DataNotFound)
        everySuspend { messageRepository.getMessageById(any(), NEWEST_ID) } returns Either.Right(newest)

        val result = interceptor.prepareMessage(reply)

        result.shouldSucceed { prepared ->
            val reference = ((prepared as Message.Regular).content as MessageContent.Text).quotedMessageReference
            assertEquals(NEWEST_ID, reference?.quotedMessageId)
        }
    }

    @Test
    fun givenMultipartReplyToEditedMessage_whenPreparing_thenQuoteUsesTheCurrentIdAndHash() = runTest {
        everySuspend { messageRepository.followReplacedMessageId(any(), any()) } returns Either.Right(EDITED_ID)
        everySuspend { messageRepository.getMessageById(any(), any()) } returns Either.Right(quoted)
        val multipartReply = reply.copy(
            content = MessageContent.Multipart(
                value = "ok",
                quotedMessageReference = MessageContent.QuoteReference(ORIGINAL_ID, null, true)
            )
        )

        interceptor.prepareMessage(multipartReply).shouldSucceed { prepared ->
            val reference = ((prepared as Message.Regular).content as MessageContent.Multipart).quotedMessageReference
            assertEquals(EDITED_ID, reference?.quotedMessageId)
            assertNotNull(reference?.quotedMessageSha256)
        }
    }

    @Test
    fun givenQuotedMessageIsGone_whenPreparing_thenPreparationFails() = runTest {
        everySuspend { messageRepository.followReplacedMessageId(any(), any()) } returns Either.Right(ORIGINAL_ID)
        everySuspend { messageRepository.getMessageById(any(), any()) } returns Either.Left(StorageFailure.DataNotFound)

        interceptor.prepareMessage(reply).shouldFail()
    }

    private companion object {
        const val ORIGINAL_ID = "original"
        const val EDITED_ID = "edited"
        const val NEWEST_ID = "newest"
    }
}
