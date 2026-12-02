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
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logger.KaliumLogger
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.SubconversationId
import com.wire.kalium.network.exceptions.KaliumException
import com.wire.kalium.persistence.dao.MetadataDAO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Nova E2E (02.12.2026, Wire-Vergleich Nr. 11): wall-clock trigger for the epoch repair of buffered MLS messages.
 *
 * [BufferedMLSMessageRecoveryTracker] repairs only once buffered messages of a conversation span more than a minute,
 * so a single message or a single call SETUP from a newer epoch never triggers it: the chat stays empty, nothing rings.
 * This scheduler starts one job per conversation/subconversation at the first buffered message. After [initialDelay]
 * (time for a commit that is still on its way), once sync is live (all pending events, including a queued commit, are
 * processed) and after [settleAfterLive], it runs [recover] in its own crypto transaction, outside the event batch.
 * [recover] compares the epochs and joins only if the local epoch is behind. Transient failures (network, 5xx) are
 * retried with [retryDelays] up to [maxAttempts]; other failures and exceptions end the job. [clear] cancels the job
 * (message decrypted, commit processed, other recovery ran). Further buffered messages do not move the deadline.
 *
 * The pending repair is stored in [store] (Grok 02.12.: the event is acknowledged, so a process that dies within the
 * delay would never repair otherwise) and re-armed by [restorePending] at session start.
 */
@Suppress("LongParameterList")
internal class BufferedMLSMessageRecoveryScheduler(
    private val scope: CoroutineScope,
    private val waitUntilLive: suspend () -> Unit,
    private val recover: suspend (ConversationId, SubconversationId?, Instant) -> Either<CoreFailure, Unit>,
    private val store: Store = Store.None,
    private val initialDelay: Duration = DEFAULT_INITIAL_DELAY,
    private val settleAfterLive: Duration = DEFAULT_SETTLE_AFTER_LIVE,
    private val retryDelays: List<Duration> = DEFAULT_RETRY_DELAYS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    private val entries = mutableMapOf<Key, Entry>()
    private val mutex = Mutex()
    private val logger by lazy { kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.EVENT_RECEIVER) }

    suspend fun onBufferedMessage(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant) {
        if (schedule(Key(conversationId, subConversationId), messageInstant, initialDelay)) {
            store.save(conversationId, subConversationId, messageInstant)
        }
    }

    /** Re-arms repairs stored by an earlier process; they still wait for live sync before running. */
    suspend fun restorePending() {
        store.loadAll().forEach { (conversationId, subConversationId, messageInstant) ->
            logger.i("Buffered MLS message: restoring the epoch repair of ${conversationId.toLogString()}")
            schedule(Key(conversationId, subConversationId), messageInstant, Duration.ZERO)
        }
    }

    suspend fun clear(conversationId: ConversationId, subConversationId: SubconversationId?) {
        val key = Key(conversationId, subConversationId)
        val removed = mutex.withLock { entries.remove(key) } ?: return // hot path: every decrypted message clears
        // A running repair is not cut off inside its crypto transaction; it just is not repeated.
        if (!removed.recovering) removed.job.cancel()
        store.remove(conversationId, subConversationId)
    }

    private suspend fun schedule(key: Key, messageInstant: Instant, delayFirst: Duration): Boolean = mutex.withLock {
        if (entries.containsKey(key)) return@withLock false
        val entry = Entry()
        entry.job = scope.launch(start = CoroutineStart.LAZY) { run(key, entry, messageInstant, delayFirst) }
        // Whatever ends the job (cancel, exception), a finished entry must not block the next buffered message.
        entry.job.invokeOnCompletion { scope.launch { mutex.withLock { if (entries[key] === entry) entries.remove(key) } } }
        entries[key] = entry
        logger.i("Buffered MLS message: epoch repair scheduled in $delayFirst for ${key.conversationId.toLogString()}")
        entry.job.start()
        true
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun run(key: Key, entry: Entry, messageInstant: Instant, delayFirst: Duration) {
        delay(delayFirst)
        awaitLive()
        var attempt = 0
        while (true) {
            if (!startRecovering(key, entry)) return
            logger.i("Buffered MLS message: verifying the epoch of ${key.conversationId.toLogString()}")
            val result = try {
                recover(key.conversationId, key.subConversationId, messageInstant)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.e("Buffered MLS message: epoch repair threw, giving up: ${exception.message}")
                finish(key, entry)
                return
            }
            mutex.withLock { entry.recovering = false }
            attempt++
            when {
                result is Either.Right -> {
                    finish(key, entry)
                    return
                }
                result is Either.Left && result.value.isTransient() && attempt < maxAttempts -> {
                    val wait = retryDelays[minOf(attempt - 1, retryDelays.lastIndex)]
                    logger.w("Buffered MLS message: epoch repair failed, retrying in $wait: ${(result as Either.Left).value}")
                    delay(wait)
                    awaitLive()
                }
                else -> {
                    logger.e("Buffered MLS message: epoch repair failed for good after $attempt attempts: $result")
                    finish(key, entry)
                    return
                }
            }
        }
    }

    private suspend fun finish(key: Key, entry: Entry) {
        val current = mutex.withLock { (entries[key] === entry).also { if (it) entries.remove(key) } }
        if (current) store.remove(key.conversationId, key.subConversationId)
    }

    private suspend fun awaitLive() {
        waitUntilLive()
        // Always a short pause after live (Grok 02.12.): events that arrive with it get processed before a join.
        delay(settleAfterLive)
    }

    private suspend fun startRecovering(key: Key, entry: Entry) = mutex.withLock {
        (entries[key] === entry).also { if (it) entry.recovering = true }
    }

    private fun CoreFailure.isTransient(): Boolean = when (this) {
        is NetworkFailure.NoNetworkConnection -> true
        is NetworkFailure.ServerMiscommunication -> when (val exception = kaliumException) {
            is KaliumException.ServerError -> true
            is KaliumException.InvalidRequestError -> exception.errorResponse.code in SERVER_ERROR_CODES
            else -> false
        }
        else -> false
    }

    private data class Key(val conversationId: ConversationId, val subConversationId: SubconversationId?)

    private class Entry {
        lateinit var job: Job
        var recovering = false
    }

    /** Persists pending repairs across process death. */
    internal interface Store {
        suspend fun save(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant)
        suspend fun remove(conversationId: ConversationId, subConversationId: SubconversationId?)
        suspend fun loadAll(): List<Triple<ConversationId, SubconversationId?, Instant>>

        object None : Store {
            override suspend fun save(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant) = Unit
            override suspend fun remove(conversationId: ConversationId, subConversationId: SubconversationId?) = Unit
            override suspend fun loadAll(): List<Triple<ConversationId, SubconversationId?, Instant>> = emptyList()
        }
    }

    /** One metadata row per pending repair, own key prefix (not the receive recovery checkpoints). */
    internal class MetadataStore(private val metadataDAO: MetadataDAO) : Store {
        private val json = Json { ignoreUnknownKeys = true }

        override suspend fun save(conversationId: ConversationId, subConversationId: SubconversationId?, messageInstant: Instant) {
            val row = Row(conversationId.value, conversationId.domain, subConversationId?.value, messageInstant.toEpochMilliseconds())
            runCatching { metadataDAO.insertValue(json.encodeToString(Row.serializer(), row), key(conversationId, subConversationId)) }
        }

        override suspend fun remove(conversationId: ConversationId, subConversationId: SubconversationId?) {
            runCatching { metadataDAO.deleteValue(key(conversationId, subConversationId)) }
        }

        override suspend fun loadAll(): List<Triple<ConversationId, SubconversationId?, Instant>> =
            runCatching { metadataDAO.valuesByKeyRange(KEY_PREFIX, KEY_PREFIX_END) }.getOrDefault(emptyMap()).values.mapNotNull {
                runCatching { json.decodeFromString(Row.serializer(), it) }.getOrNull()?.let { row ->
                    Triple(
                        ConversationId(row.value, row.domain),
                        row.subconversation?.let(::SubconversationId),
                        Instant.fromEpochMilliseconds(row.instantMs)
                    )
                }
            }

        private fun key(conversationId: ConversationId, subConversationId: SubconversationId?) =
            "$KEY_PREFIX${conversationId.value}@${conversationId.domain}/${subConversationId?.value ?: "-"}"

        @Serializable
        private data class Row(
            @SerialName("value") val value: String,
            @SerialName("domain") val domain: String,
            @SerialName("sub") val subconversation: String?,
            @SerialName("instantMs") val instantMs: Long,
        )
    }

    internal companion object {
        val DEFAULT_INITIAL_DELAY = 15.seconds
        val DEFAULT_SETTLE_AFTER_LIVE = 2.seconds
        val DEFAULT_RETRY_DELAYS = listOf(15.seconds, 30.seconds, 60.seconds)
        const val DEFAULT_MAX_ATTEMPTS = 8
        private val SERVER_ERROR_CODES = 500..599
        const val KEY_PREFIX = "novaBufferedMlsRepair:"
        const val KEY_PREFIX_END = "novaBufferedMlsRepair;"
    }
}
