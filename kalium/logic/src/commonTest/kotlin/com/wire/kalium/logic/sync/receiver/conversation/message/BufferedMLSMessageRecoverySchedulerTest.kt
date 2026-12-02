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
import com.wire.kalium.common.error.MLSFailure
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

    /** 15 s initial delay plus the 2 s pause after live. */
    private val firstRun = 17.seconds

    private class MemoryStore : BufferedMLSMessageRecoveryScheduler.Store {
        val rows = mutableMapOf<Pair<ConversationId, SubconversationId?>, Instant>()
        override suspend fun save(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant) {
            rows[conversationId to subConversationId] = messageInstant
        }
        override suspend fun remove(conversationId: ConversationId, subConversationId: SubconversationId?) {
            rows.remove(conversationId to subConversationId)
        }
        override suspend fun loadAll() = rows.map { (key, value) -> Triple(key.first, key.second, value) }
    }

    private class Arrangement(scope: TestScope, val store: MemoryStore = MemoryStore()) {
        val calls = mutableListOf<Pair<ConversationId, SubconversationId?>>()
        val results = ArrayDeque<Either<CoreFailure, Unit>>()
        var live = CompletableDeferred(Unit)
        var recoverGate: CompletableDeferred<Unit>? = null
        var throwOnRecover = false
        val scheduler = BufferedMLSMessageRecoveryScheduler(
            scope = scope.backgroundScope,
            waitUntilLive = { live.await() },
            recover = { conversationId, subConversationId, _ ->
                calls += conversationId to subConversationId
                recoverGate?.await()
                if (throwOnRecover) error("transaction failed")
                results.removeFirstOrNull() ?: Either.Right(Unit)
            },
            store = store,
        )
    }

    private val noNetwork = Either.Left(NetworkFailure.NoNetworkConnection(null))

    @Test
    fun givenOneBufferedMessage_thenNoRepairBeforeTheDelayAndExactlyOneAfter() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        assertEquals(1, arrangement.store.rows.size)
        advanceTimeBy(firstRun - 1.milliseconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(listOf<Pair<ConversationId, SubconversationId?>>(conversationA to null), arrangement.calls)
        assertEquals(0, arrangement.store.rows.size)
        advanceTimeBy(60.seconds * 5)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenClearBeforeTheDelay_thenNoRepairAndNothingStored() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(10.seconds)
        arrangement.scheduler.clear(conversationA, null)
        assertEquals(0, arrangement.store.rows.size)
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
        advanceTimeBy(firstRun - 10.seconds)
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
        advanceTimeBy(firstRun)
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
    fun givenTransientFailures_thenRetriedWithBackoffUntilItWorks() = runTest {
        val arrangement = Arrangement(this)
        arrangement.results += noNetwork
        arrangement.results += noNetwork
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        advanceTimeBy(15.seconds + 2.seconds)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
        advanceTimeBy(30.seconds + 2.seconds - 1.milliseconds)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(3, arrangement.calls.size)
        assertEquals(0, arrangement.store.rows.size)
        advanceTimeBy(60.seconds * 10)
        runCurrent()
        assertEquals(3, arrangement.calls.size)
    }

    @Test
    fun givenTransientFailuresKeepComing_thenTheAttemptsAreBounded() = runTest {
        val arrangement = Arrangement(this)
        repeat(20) { arrangement.results += noNetwork }
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(60.seconds * 60)
        runCurrent()
        assertEquals(BufferedMLSMessageRecoveryScheduler.DEFAULT_MAX_ATTEMPTS, arrangement.calls.size)
        assertEquals(0, arrangement.store.rows.size)
        // A new buffered message can schedule again.
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        assertEquals(1, arrangement.store.rows.size)
    }

    @Test
    fun givenAPermanentFailure_thenNoRetry() = runTest {
        val arrangement = Arrangement(this)
        arrangement.results += Either.Left(MLSFailure.ConversationDoesNotSupportMLS)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(60.seconds * 10)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        assertEquals(0, arrangement.store.rows.size)
    }

    @Test
    fun givenRecoverThrows_thenTheEntryIsReleasedForTheNextBufferedMessage() = runTest {
        val arrangement = Arrangement(this)
        arrangement.throwOnRecover = true
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        arrangement.throwOnRecover = false
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
    }

    @Test
    fun givenClearDuringARunningRepair_thenItFinishesAndIsNotRepeated() = runTest {
        val arrangement = Arrangement(this)
        arrangement.results += noNetwork
        arrangement.recoverGate = CompletableDeferred()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
        arrangement.scheduler.clear(conversationA, null)
        arrangement.recoverGate!!.complete(Unit)
        advanceTimeBy(60.seconds * 5)
        runCurrent()
        assertEquals(1, arrangement.calls.size)
    }

    @Test
    fun givenAStoredRepairFromAnEarlierProcess_whenRestoring_thenItRunsAfterLive() = runTest {
        val store = MemoryStore()
        store.rows[conversationA to null] = instant
        val arrangement = Arrangement(this, store)
        arrangement.live = CompletableDeferred()
        arrangement.scheduler.restorePending()
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(0, arrangement.calls.size)
        arrangement.live.complete(Unit)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(listOf<Pair<ConversationId, SubconversationId?>>(conversationA to null), arrangement.calls)
        assertEquals(0, store.rows.size)
    }

    @Test
    fun givenANewBufferedMessageAfterARepair_thenANewJobStarts() = runTest {
        val arrangement = Arrangement(this)
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        arrangement.scheduler.onBufferedMessage(conversationA, null, instant)
        advanceTimeBy(firstRun)
        runCurrent()
        assertEquals(2, arrangement.calls.size)
    }
}
