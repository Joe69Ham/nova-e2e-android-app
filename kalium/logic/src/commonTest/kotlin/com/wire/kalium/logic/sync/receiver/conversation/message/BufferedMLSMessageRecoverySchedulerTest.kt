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
package com.wire.kalium.logic.sync.receiver.conversation.message

import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.common.error.NetworkFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.SubconversationId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Nova E2E (02.12.2026, Wire-Vergleich Nr. 11)
@OptIn(ExperimentalCoroutinesApi::class)
class BufferedMLSMessageRecoverySchedulerTest {

    private val conversationA = ConversationId("a", "domain")
    private val conversationB = ConversationId("b", "domain")
    private val subconversation = SubconversationId("call")
    private val instant = Instant.fromEpochMilliseconds(1_000)

    private class Arrangement(scope: TestScope) {
        val calls = mutableListOf<Pair<ConversationId, SubconversationId?>>()
        val results = ArrayDeque<Either<CoreFailure, Unit>>()
        var live = CompletableDeferred(Unit)
        var recoverGate: CompletableDeferred<Unit>? = null
        val scheduler = BufferedMLSMessageRecoveryScheduler(
            scope = scope.backgroundScope,
            waitUntilLive = { live.await() },
            recover = { conversationId, subConversationId, _ ->
                calls += conversationId to subConversationId
                recoverGate?.await()
                results.removeFirstOrNull() ?: Either.Right(Unit)
            },
            timeSource = scope.testScheduler.timeSource,
        )
    }

    @Test
    fun givenOneBufferedMessage_thenNoRepairBeforeTheDelayAndExactlyOneAfter() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(15.seconds - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(listOf(conversationA to null), arrangement.calls)
        advanceTimeBy(5 * 60.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenClearBeforeTheDelay_thenNoRepair() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(10.seconds)
        arrangement.scheduler.clear(conversationA, null)
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
    }

    @Test
    fun givenMoreBufferedMessages_thenTheDeadlineDoesNotMoveAndOnlyOneJobRuns() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(10.seconds)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenConversationsAndSubconversations_thenTheyAreRepairedSeparately() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        arrangement.scheduler.onBufferedMessage(conversationA, subconversation, instant)
        arrangement.scheduler.onBufferedMessage(conversationB, null, instant)
        arrangement.scheduler.clear(conversationA, subconversation)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(setOf(conversationA to null, conversationB to null), arrangement.calls.toSet())
    }

    @Test
    fun givenSyncNotLive_thenNoRepairUntilLivePlusSettle() = runTest {
        val arrangement = Arrangement(this)
        arrangement.live = CompletableDeferred()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
        arrangement.live.complete(Unit)
        advanceTimeBy(2.seconds - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenClearWhileWaitingForLive_thenNoRepair() = runTest {
        val arrangement = Arrangement(this)
        arrangement.live = CompletableDeferred()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(30.seconds)
        arrangement.scheduler.clear(conversationA, null)
        arrangement.live.complete(Unit)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
    }

    @Test
    fun givenRepairFails_thenItIsRetriedWithBackoffUntilItWorks() = runTest {
        val arrangement = Arrangement(this)
        arrangement.results += Either.Left(NetworkFailure.NoNetworkConnection(null))
        arrangement.results += Either.Left(NetworkFailure.NoNetworkConnection(null))
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
        advanceTimeBy(30.seconds - 1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(3, arrangement.calls.size)
        advanceTimeBy(10 * 60.seconds)
        runCurrent()
        assertEquals(3, arrangement.calls.size)
    }

    @Test
    fun givenClearDuringARunningRepair_thenItFinishesAndIsNotRepeated() = runTest {
        val arrangement = Arrangement(this)
        arrangement.results += Either.Left(NetworkFailure.NoNetworkConnection(null))
        arrangement.recoverGate = CompletableDeferred()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        arrangement.scheduler.clear(conversationA, null)
        arrangement.recoverGate!!.complete(Unit)
        advanceTimeBy(5 * 60.seconds)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenANewBufferedMessageAfterARepair_thenANewJobStarts() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(15.seconds)
        runCurrent()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
    }
}
