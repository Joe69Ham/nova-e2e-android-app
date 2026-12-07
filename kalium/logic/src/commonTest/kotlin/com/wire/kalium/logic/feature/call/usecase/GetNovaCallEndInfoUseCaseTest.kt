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
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.framework.TestCall
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class GetNovaCallEndInfoUseCaseTest {

    @Test
    fun givenNoCallMetadata_whenReading_thenReturnsNull() {
        assertNull(GetNovaCallEndInfoUseCaseImpl(repository(null))(conversationId, null))
    }

    @Test
    fun givenAnEndedAttempt_whenReading_thenAllFieldsComeFromTheSameEntry() {
        val first = Instant.fromEpochMilliseconds(1_000)
        val ended = Instant.fromEpochMilliseconds(9_000)
        val metadata = metadata(status = CallStatus.CLOSED).copy(
            novaAttemptId = "attempt-1",
            establishedTime = Instant.fromEpochMilliseconds(5_000),
            novaFirstEstablishedTime = first,
            novaEndCause = NovaCallEndCause.NORMAL,
            novaEndedTime = ended,
            novaStoredAsMissed = true,
        )

        val info = GetNovaCallEndInfoUseCaseImpl(repository(metadata))(conversationId, null)

        assertEquals(
            NovaCallEndInfo(
                attemptId = "attempt-1",
                conversationType = Conversation.Type.OneOnOne,
                callStatus = CallStatus.CLOSED,
                callerId = TestCall.CALLER_ID,
                establishedTime = first,
                endCause = NovaCallEndCause.NORMAL,
                localEnd = false,
                endedTime = ended,
                answeredElsewhere = false,
                storedAsMissed = true,
            ),
            info,
        )
    }

    @Test
    fun givenNoFirstEstablishedTime_whenReading_thenTheEstablishedTimeIsUsed() {
        val established = Instant.fromEpochMilliseconds(5_000)
        val info = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.CLOSED).copy(establishedTime = established))
        )(conversationId, null)

        assertEquals(established, info?.establishedTime)
    }

    @Test
    fun givenTheNovaDeclineCause_whenReading_thenDeclinedByCalleeIsTrue() {
        val info = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.CLOSED).copy(novaEndCause = NovaCallEndCause.DECLINED_BY_CALLEE))
        )(conversationId, null)

        assertTrue(info!!.declinedByCallee)
    }

    @Test
    fun givenALocalEnd_whenReading_thenLocalEndIsPassedOn() {
        val info = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.CLOSED).copy(novaEndCause = NovaCallEndCause.LOCAL, novaLocalEnd = true))
        )(conversationId, null)

        assertTrue(info!!.localEnd)
        assertFalse(info.declinedByCallee)
    }

    @Test
    fun givenAnsweredElsewhereAsCauseOrFlag_whenReading_thenAnsweredElsewhereIsTrue() {
        val byFlag = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.CLOSED).copy(callAnsweredElsewhere = true))
        )(conversationId, null)
        val byCause = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.CLOSED).copy(novaEndCause = NovaCallEndCause.ANSWERED_ELSEWHERE))
        )(conversationId, null)

        assertTrue(byFlag!!.answeredElsewhere)
        assertTrue(byCause!!.answeredElsewhere)
    }

    @Test
    fun givenHandledOnAnotherOwnClient_whenReading_thenItCountsAsAnsweredElsewhere() {
        val info = GetNovaCallEndInfoUseCaseImpl(
            repository(metadata(status = CallStatus.MISSED).copy(novaStoredAsMissed = true, novaHandledElsewhere = true))
        )(conversationId, null)

        assertTrue(info!!.answeredElsewhere)
    }

    @Test
    fun givenTheMetadataChanges_whenObserving_thenEachSnapshotIsEmitted() = runTest {
        val flow = MutableStateFlow<CallMetadata?>(metadata(status = CallStatus.MISSED).copy(novaStoredAsMissed = true))
        val repository = mock<CallRepository>(mode = MockMode.autoUnit).also {
            every { it.observeCallMetadata(conversationId) } returns flow
        }
        val observe = ObserveNovaCallEndInfoUseCaseImpl(repository)(conversationId)

        assertFalse(observe.first()!!.answeredElsewhere)
        flow.value = flow.value!!.copy(novaHandledElsewhere = true)
        assertTrue(observe.first()!!.answeredElsewhere)
    }

    @Test
    fun givenAnAttemptId_whenReading_thenExactlyThatAttemptIsRead() {
        val observed = metadata(status = CallStatus.MISSED).copy(novaAttemptId = "attempt-a", novaStoredAsMissed = true)
        val repository = mock<CallRepository>(mode = MockMode.autoUnit).also {
            every { it.getCallMetadataForAttempt(conversationId, "attempt-a") } returns observed
            every { it.getCallMetadataForAttempt(conversationId, "unknown") } returns null
        }

        assertEquals("attempt-a", GetNovaCallEndInfoUseCaseImpl(repository)(conversationId, "attempt-a")?.attemptId)
        assertNull(GetNovaCallEndInfoUseCaseImpl(repository)(conversationId, "unknown"))
    }

    private fun repository(metadata: CallMetadata?): CallRepository =
        mock<CallRepository>(mode = MockMode.autoUnit).also { repository ->
            every { repository.getCallMetadata(conversationId) } returns metadata
        }

    private fun metadata(status: CallStatus) = CallMetadata(
        callerId = TestCall.CALLER_ID,
        isMuted = false,
        isCameraOn = false,
        isCbrEnabled = false,
        conversationName = "Name",
        conversationType = Conversation.Type.OneOnOne,
        callerName = "Caller",
        callerTeamName = null,
        establishedTime = null,
        callStatus = status,
        protocol = Conversation.ProtocolInfo.Proteus,
    )

    private companion object {
        val conversationId = ConversationId("conversation", "domain")
    }
}
