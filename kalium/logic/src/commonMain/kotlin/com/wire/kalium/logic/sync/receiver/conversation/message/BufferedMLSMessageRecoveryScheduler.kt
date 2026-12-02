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
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logger.KaliumLogger
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.SubconversationId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Nova E2E (02.12.2026, Wire-Vergleich Nr. 11): wall-clock trigger for the epoch repair of buffered MLS messages.
 *
 * [BufferedMLSMessageRecoveryTracker] repairs only once buffered messages of a conversation span more than a minute,
 * so a single message or a single call SETUP from a newer epoch never triggers it: the chat stays empty, nothing rings.
 * This scheduler starts one job per conversation/subconversation at the first buffered message. After [initialDelay]
 * (time for a commit that is still on its way) and once sync is live (plus [settleAfterLive] if live came only later),
 * it runs [recover] in its own crypto transaction, outside the event batch. [recover] compares the epochs and joins only
 * if the local epoch is behind, so an early run costs one conversation fetch. Failures are retried with
 * [retryDelays] (last value repeats) while the entry is current. [clear] cancels the job (message decrypted, commit
 * processed, other recovery ran). Further buffered messages do not move the deadline.
 * In memory only: a process that dies within the delay loses the trigger (open point).
 */
internal class BufferedMLSMessageRecoveryScheduler(
    private val scope: CoroutineScope,
    private val waitUntilLive: suspend () -> Unit,
    private val recover: suspend (ConversationId, SubconversationId?, Instant) -> Either<CoreFailure, Unit>,
    private val initialDelay: Duration = DEFAULT_INITIAL_DELAY,
    private val settleAfterLive: Duration = DEFAULT_SETTLE_AFTER_LIVE,
    private val retryDelays: List<Duration> = DEFAULT_RETRY_DELAYS,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val entries = mutableMapOf<Key, Entry>()
    private val mutex = Mutex()
    private val logger by lazy { kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.EVENT_RECEIVER) }

    suspend fun onBufferedMessage(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant) {
        val key = Key(conversationId, subConversationId)
        mutex.withLock {
            if (entries.containsKey(key)) return
            val entry = Entry()
            entry.job = scope.launch(start = CoroutineStart.LAZY) { run(key, entry, messageInstant) }
            entries[key] = entry
            logger.i("Buffered MLS message: epoch repair scheduled in $initialDelay for ${conversationId.toLogString()}")
            entry.job.start()
        }
    }

    suspend fun clear(conversationId: ConversationId, subConversationId: SubconversationId?) {
        val toCancel = mutex.withLock {
            // A running repair is not cut off inside its crypto transaction; it just is not repeated.
            entries.remove(Key(conversationId, subConversationId))?.takeIf { !it.recovering }
        }
        toCancel?.job?.cancel()
    }

    private suspend fun run(key: Key, entry: Entry, messageInstant: Instant) {
        delay(initialDelay)
        awaitLive()
        var attempt = 0
        while (true) {
            if (!startRecovering(key, entry)) return
            logger.i("Buffered MLS message: verifying the epoch of ${key.conversationId.toLogString()}")
            val result = recover(key.conversationId, key.subConversationId, messageInstant)
            mutex.withLock { entry.recovering = false }
            when (result) {
                is Either.Right -> {
                    mutex.withLock { if (entries[key] === entry) entries.remove(key) }
                    return
                }
                is Either.Left -> {
                    val wait = retryDelays[minOf(attempt, retryDelays.lastIndex)]
                    logger.w("Buffered MLS message: epoch repair failed, retrying in $wait: ${result.value}")
                    attempt++
                    delay(wait)
                    awaitLive()
                }
            }
        }
    }

    private suspend fun awaitLive() {
        val mark = timeSource.markNow()
        waitUntilLive()
        // Live came only now: give the events that arrive with it a moment before a join is decided.
        if (mark.elapsedNow() > LIVE_WAIT_THRESHOLD) delay(settleAfterLive)
    }

    private suspend fun startRecovering(key: Key, entry: Entry) = mutex.withLock {
        (entries[key] === entry).also { if (it) entry.recovering = true }
    }

    private data class Key(val conversationId: ConversationId, val subConversationId: SubconversationId?)

    private class Entry {
        lateinit var job: Job
        var recovering = false
    }

    internal companion object {
        val DEFAULT_INITIAL_DELAY = 15.seconds
        val DEFAULT_SETTLE_AFTER_LIVE = 2.seconds
        val DEFAULT_RETRY_DELAYS = listOf(15.seconds, 30.seconds, 60.seconds)
        val LIVE_WAIT_THRESHOLD = 100.milliseconds
    }
}
