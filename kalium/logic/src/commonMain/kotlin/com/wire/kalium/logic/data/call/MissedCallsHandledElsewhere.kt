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
package com.wire.kalium.logic.data.call

import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Remembers which incoming calls this user already answered or rejected on another own client,
 * so a late AVS "missed" report for exactly that call is not shown as a missed call.
 *
 * A call is identified by conversation, caller and the second of the caller's SETUP. That second is
 * what AVS hands back to the missed handler, because kalium passes `message.date.epochSeconds` as
 * `msg_time` to `wcall_recv_msg`.
 *
 * An answer (own SETUP with `resp: true`) or REJECT from another own client at time `T` is attributed
 * to an incoming SETUP in the same conversation that is not later than `T` and at most [answerWindow]
 * older. A classic 1:1 SETUP rings at most [RING_DURATION] (AVS `timeout_setup`); after that nobody can
 * answer or reject it, so a later signal belongs to another call, e.g. a new call whose SETUP never
 * reached this device. [ANSWER_TOLERANCE] covers that both instants are backend receive times: the
 * SETUP reaches the answering device and its answer reaches the backend a few seconds late.
 * Among those, the newest SETUP is taken. The econn `sessid` is not used: in 1:1 the answer and the
 * REJECT carry the answering client's own local session id, never the caller's, so it cannot tie them
 * to a SETUP.
 *
 * Pure in-memory state, updated lock-free by compare-and-set and bounded to [maxEntries] calls,
 * so it is safe to call from the event pipeline and from the AVS callback thread.
 */
internal class MissedCallsHandledElsewhere(
    private val maxEntries: Int = MAX_ENTRIES,
    private val answerWindow: Duration = ANSWER_WINDOW,
) {

    data class CallKey(
        val conversationId: ConversationId,
        val callerId: UserId,
        val setupEpochSeconds: Long,
    )

    /** A missed call this process stored, and the id of its message. */
    data class StoredMissedCall(val key: CallKey, val messageId: String)

    private sealed interface Status {
        data object Handled : Status
        data object Persisting : Status
        data class Persisted(val messageId: String) : Status

        /** Claimed, but this process stored nothing for it: an existing row is kept, never deleted. */
        data object Kept : Status
    }

    private data class Setup(val key: CallKey, val time: Instant)

    private data class State(
        val setups: List<Setup> = emptyList(),
        val statuses: Map<CallKey, Status> = emptyMap(),
    )

    private val state = MutableStateFlow(State())

    /** An incoming SETUP offer from [callerId] (never the self user) in [conversationId]. */
    fun onIncomingSetup(conversationId: ConversationId, callerId: UserId, time: Instant) {
        val setup = Setup(CallKey(conversationId, callerId, time.epochSeconds), time)
        mutate { current ->
            val setups = (current.setups.filterNot { it.key == setup.key } + setup).takeLast(maxEntries)
            current.copy(setups = setups) to Unit
        }
    }

    /**
     * Another own client answered or rejected a call in [conversationId] at [time].
     * Returns the missed call this process already stored for exactly that call, which the caller should
     * delete; null otherwise.
     */
    fun onHandledOnAnotherSelfClient(conversationId: ConversationId, time: Instant): StoredMissedCall? = mutate { current ->
        val setup = current.setups
            .filter { it.key.conversationId == conversationId && it.time <= time && time - it.time <= answerWindow }
            .maxByOrNull { it.time }
            ?: return@mutate current to null
        val previous = current.statuses[setup.key]
        val next = current.copy(statuses = current.statuses.withStatus(setup.key, Status.Handled))
        next to (previous as? Status.Persisted)?.let { StoredMissedCall(setup.key, it.messageId) }
    }

    /**
     * The call that an answer or reject from another own client at [time] belongs to: the same rule as
     * [onHandledOnAnotherSelfClient] (newest SETUP not later than [time] and within the answer window). Read only.
     */
    fun handledSetup(conversationId: ConversationId, time: Instant): CallKey? =
        state.value.setups
            .filter { it.key.conversationId == conversationId && it.time <= time && time - it.time <= answerWindow }
            .maxByOrNull { it.time }
            ?.key

    /** The newest SETUP from [callerId] in [conversationId] not older than the answer window before [now]. */
    fun newestSetupFrom(conversationId: ConversationId, callerId: UserId, now: Instant): CallKey? =
        state.value.setups
            .filter { it.key.conversationId == conversationId && it.key.callerId == callerId && now - it.time <= answerWindow }
            .maxByOrNull { it.time }
            ?.key

    /** True when an answer or reject from another own client was attributed to exactly [key]. */
    fun isHandled(key: CallKey): Boolean = state.value.statuses[key] == Status.Handled

    /** False when that call was handled on another own client, so it must not be stored as missed. */
    fun tryClaimForPersisting(key: CallKey): Boolean = mutate { current ->
        when (current.statuses[key]) {
            Status.Handled -> current to false
            null -> current.copy(statuses = current.statuses.withStatus(key, Status.Persisting)) to true
            else -> current to true
        }
    }

    /**
     * Records the id of the stored missed call. Returns true when that call was handled on another own
     * client while it was being stored, so the caller should delete exactly that message.
     */
    fun onPersisted(key: CallKey, messageId: String): Boolean = mutate { current ->
        if (current.statuses[key] == Status.Handled) {
            current to true
        } else {
            current.copy(statuses = current.statuses.withStatus(key, Status.Persisted(messageId))) to false
        }
    }

    /**
     * The claimed call was not stored by this process: the row already existed (from an earlier run) or the
     * insert failed. A pending claim ends as [Status.Kept], so a later answer or reject deletes nothing.
     * A call already [Status.Persisted] by this process keeps its id: a duplicate report found exactly that
     * row, so it is still the one to delete. [Status.Handled] stays as it is.
     */
    fun onNotStored(key: CallKey) {
        mutate { current ->
            if (current.statuses[key] == Status.Persisting) {
                current.copy(statuses = current.statuses.withStatus(key, Status.Kept)) to Unit
            } else {
                current to Unit
            }
        }
    }

    private fun Map<CallKey, Status>.withStatus(key: CallKey, status: Status): Map<CallKey, Status> {
        val updated = LinkedHashMap<CallKey, Status>(this)
        updated.remove(key)
        updated[key] = status
        return if (updated.size <= maxEntries) updated else updated.entries.toList().takeLast(maxEntries)
            .associateTo(LinkedHashMap()) { it.key to it.value }
    }

    private inline fun <R> mutate(transform: (State) -> Pair<State, R>): R {
        while (true) {
            val current = state.value
            val (next, result) = transform(current)
            if (next === current || state.compareAndSet(current, next)) return result
        }
    }

    internal companion object {
        const val MAX_ENTRIES = 32
        val RING_DURATION: Duration = 60.seconds
        val ANSWER_TOLERANCE: Duration = 5.seconds
        val ANSWER_WINDOW: Duration = RING_DURATION + ANSWER_TOLERANCE
    }
}
