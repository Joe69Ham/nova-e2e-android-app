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

package com.wire.kalium.logic.feature.call.usecase

import com.wire.kalium.logic.data.call.CallMetadata
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallDecline
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.framework.TestCall
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class GetNovaCallEndInfoUseCaseTest {

    @Test
    fun givenNoCallMetadata_whenReading_thenReturnsNull() {
        val repository = repository(metadata = null, decline = NovaCallDecline())

        assertNull(GetNovaCallEndInfoUseCaseImpl(repository)(conversationId))
    }

    @Test
    fun givenEstablishedCall_whenReading_thenCopiesTheEndFacts() {
        val established = Instant.fromEpochMilliseconds(1_000)
        val repository = repository(
            metadata = metadata(status = CallStatus.CLOSED, establishedTime = established, answeredElsewhere = false),
            decline = NovaCallDecline(),
        )

        val info = GetNovaCallEndInfoUseCaseImpl(repository)(conversationId)

        assertEquals(
            NovaCallEndInfo(
                conversationType = Conversation.Type.OneOnOne,
                callStatus = CallStatus.CLOSED,
                callerId = TestCall.CALLER_ID,
                establishedTime = established,
                answeredElsewhere = false,
                declinedByCallee = false,
            ),
            info,
        )
    }

    @Test
    fun givenCalleeDeclinedWithNovaSignal_whenReading_thenDeclinedByCalleeIsTrue() {
        val decline = NovaCallDecline().apply { markDeclinedByCallee(conversationId) }
        val repository = repository(metadata = metadata(status = CallStatus.CLOSED), decline = decline)

        assertEquals(true, GetNovaCallEndInfoUseCaseImpl(repository)(conversationId)?.declinedByCallee)
    }

    @Test
    fun givenDeclineInAnotherConversation_whenReading_thenDeclinedByCalleeIsFalse() {
        val decline = NovaCallDecline().apply { markDeclinedByCallee(ConversationId("other", "domain")) }
        val repository = repository(metadata = metadata(status = CallStatus.CLOSED), decline = decline)

        assertEquals(false, GetNovaCallEndInfoUseCaseImpl(repository)(conversationId)?.declinedByCallee)
    }

    @Test
    fun givenAnsweredElsewhere_whenReading_thenTheFlagIsPassedOn() {
        val repository = repository(
            metadata = metadata(status = CallStatus.CLOSED, answeredElsewhere = true),
            decline = NovaCallDecline(),
        )

        assertEquals(true, GetNovaCallEndInfoUseCaseImpl(repository)(conversationId)?.answeredElsewhere)
    }

    private fun repository(metadata: CallMetadata?, decline: NovaCallDecline): CallRepository =
        mock<CallRepository>(mode = MockMode.autoUnit).also { repository ->
            every { repository.getCallMetadata(conversationId) } returns metadata
            every { repository.novaCallDecline } returns decline
        }

    private fun metadata(
        status: CallStatus,
        establishedTime: Instant? = null,
        answeredElsewhere: Boolean = false,
    ) = CallMetadata(
        callerId = TestCall.CALLER_ID,
        isMuted = false,
        isCameraOn = false,
        isCbrEnabled = false,
        conversationName = "Name",
        conversationType = Conversation.Type.OneOnOne,
        callerName = "Caller",
        callerTeamName = null,
        establishedTime = establishedTime,
        callStatus = status,
        callAnsweredElsewhere = answeredElsewhere,
        protocol = Conversation.ProtocolInfo.Proteus,
    )

    private companion object {
        val conversationId = ConversationId("conversation", "domain")
    }
}
