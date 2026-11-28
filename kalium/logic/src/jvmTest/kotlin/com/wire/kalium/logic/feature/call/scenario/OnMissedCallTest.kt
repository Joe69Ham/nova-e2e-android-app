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
package com.wire.kalium.logic.feature.call.scenario

import com.wire.kalium.calling.types.Uint32_t
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.framework.TestConversation
import com.wire.kalium.logic.framework.TestUser
import dev.mokkery.MockMode
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify.VerifyMode
import dev.mokkery.verifySuspend
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnMissedCallTest {
    private val testScope = TestScope()

    @Test
    fun givenLateIncomingCall_whenMissedHandlerRuns_thenPersistMissedCallWithCallerAndTime() = testScope.runTest {
        val (arrangement, onMissedCall) = Arrangement(testScope).arrange()
        val messageTime = nativeMessageTime()
        assertEquals(0L, messageTime.value)
        assertEquals(EPOCH_SECONDS, messageTime.toLong())

        onMissedCall.onMissedCall(
            conversationId = TestConversation.ID.toString(),
            messageTime = messageTime,
            userId = TestUser.OTHER_USER_ID.toString(),
            clientId = "caller-client",
            isVideoCall = false,
            arg = null,
        )
        advanceUntilIdle()

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callRepository.persistMissedCall(
                TestConversation.ID,
                TestUser.OTHER_USER_ID,
                MISSED_AT,
            )
        }
    }

    @Test
    fun givenLateIncomingCall_whenMissedHandlerRuns_thenWaitTheGraceDelayBeforePersisting() = testScope.runTest {
        val (arrangement, onMissedCall) = Arrangement(testScope).arrange()

        onMissedCall.onMissedCall(
            conversationId = TestConversation.ID.toString(),
            messageTime = nativeMessageTime(),
            userId = TestUser.OTHER_USER_ID.toString(),
            clientId = "caller-client",
            isVideoCall = false,
            arg = null,
        )
        advanceTimeBy(OnMissedCall.GRACE_DELAY - 1.milliseconds)
        runCurrent()

        verifySuspend(VerifyMode.not) {
            arrangement.callRepository.persistMissedCall(any(), any(), any())
        }

        advanceTimeBy(2.milliseconds)
        runCurrent()

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callRepository.persistMissedCall(TestConversation.ID, TestUser.OTHER_USER_ID, MISSED_AT)
        }
    }

    @Test
    fun givenCallerIsSelfUser_whenMissedHandlerRuns_thenDoNotPersist() = testScope.runTest {
        val (arrangement, onMissedCall) = Arrangement(testScope).arrange()

        onMissedCall.onMissedCall(
            conversationId = TestConversation.ID.toString(),
            messageTime = nativeMessageTime(),
            userId = TestUser.SELF.id.toString(),
            clientId = "caller-client",
            isVideoCall = true,
            arg = null,
        )
        advanceUntilIdle()

        verifySuspend(VerifyMode.not) {
            arrangement.callRepository.hasPersistedMissedCall(any(), any(), any())
            arrangement.callRepository.persistMissedCall(any(), any(), any())
        }
    }

    @Test
    fun givenUnqualifiedIds_whenMissedHandlerRuns_thenPersistWithTheSelfDomain() = testScope.runTest {
        val (arrangement, onMissedCall) = Arrangement(testScope).arrange()
        val conversationId = ConversationId("bare-conversation", TestUser.SELF.id.domain)
        val callerId = UserId("bare-caller", TestUser.SELF.id.domain)

        onMissedCall.onMissedCall(
            conversationId = "bare-conversation",
            messageTime = nativeMessageTime(),
            userId = "bare-caller",
            clientId = null,
            isVideoCall = false,
            arg = null,
        )
        advanceUntilIdle()

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callRepository.persistMissedCall(conversationId, callerId, MISSED_AT)
        }
    }

    @Test
    fun givenUnqualifiedSelfId_whenMissedHandlerRuns_thenDoNotPersist() = testScope.runTest {
        val (arrangement, onMissedCall) = Arrangement(testScope).arrange()

        onMissedCall.onMissedCall(
            conversationId = "bare-conversation",
            messageTime = nativeMessageTime(),
            userId = TestUser.SELF.id.value,
            clientId = null,
            isVideoCall = false,
            arg = null,
        )
        advanceUntilIdle()

        verifySuspend(VerifyMode.not) {
            arrangement.callRepository.persistMissedCall(any(), any(), any())
        }
    }

    private class Arrangement(val testScope: TestScope) {
        val callRepository: CallRepository = mock<CallRepository>(mode = MockMode.autoUnit)
        val qualifiedIdMapper = QualifiedIdMapper(TestUser.SELF.id)

        fun arrange() = this to OnMissedCall(
            callRepository = callRepository,
            scope = testScope,
            qualifiedIdMapper = qualifiedIdMapper,
            selfUserId = TestUser.SELF.id,
        )
    }

    private companion object {
        const val EPOCH_SECONDS = 1_700_000_000L
        val MISSED_AT: Instant = Instant.fromEpochSeconds(EPOCH_SECONDS)

        /** Same path JNA uses for a callback argument: no-arg constructor, then setValue. */
        fun nativeMessageTime(epochSeconds: Long = EPOCH_SECONDS): Uint32_t =
            Uint32_t().fromNative(epochSeconds, null) as Uint32_t
    }
}
