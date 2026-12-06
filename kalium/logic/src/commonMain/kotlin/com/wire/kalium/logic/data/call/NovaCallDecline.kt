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

import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Nova decline signal, wire format v1 (docs: grok-auftraege/anruf-ablehnen-klingeln-20261206/NOVA-REJECT-SCHEMA.md).
 *
 * Wire never tells a 1:1 caller that the callee declined: AVS sends REJECT only to the callee's own clients, so
 * the caller rings until the AVS timeout. On an explicit decline Nova additionally sends
 * `{"type":"NOVA_REJECT","nova_v":1,"sessid":"<sessid of the caller's offer>"}` inside the normal E2EE calling
 * message. The caller ends its own still ringing call only when that `sessid` is the one of the offer it sent
 * itself. Old Nova and Wire clients hand the unknown type to AVS, which drops it, so they keep the old timeout.
 *
 * This class only remembers offers in memory: the last offer this client sent and the last offer it received,
 * per conversation. Updates are lock-free (compare-and-set on immutable maps), so it is safe to call from the
 * event pipeline and from the AVS callback thread.
 */
internal class NovaCallDecline(private val maxEntries: Int = MAX_ENTRIES) {

    /** The last offer received in a conversation: who sent it, from which client, and its session id. */
    data class IncomingOffer(val callerId: UserId, val callerClientId: ClientId, val sessid: String)

    private val ownOffers = MutableStateFlow<Map<ConversationId, String>>(emptyMap())
    private val incomingOffers = MutableStateFlow<Map<ConversationId, IncomingOffer>>(emptyMap())
    private val _declinedByCallee = MutableSharedFlow<ConversationId>(extraBufferCapacity = EVENT_BUFFER)

    /** Conversations whose own outgoing call the callee declined with a valid Nova signal, once per attempt. */
    val declinedByCallee: SharedFlow<ConversationId> = _declinedByCallee.asSharedFlow()

    /** This client sent an offer (SETUP or CONFSTART, not an answer) with [sessid] in [conversationId]. */
    fun onOwnOffer(conversationId: ConversationId, sessid: String) {
        ownOffers.update { it.putBounded(conversationId, sessid) }
    }

    /** An offer from another user's client arrived in [conversationId]. */
    fun onIncomingOffer(conversationId: ConversationId, offer: IncomingOffer) {
        incomingOffers.update { it.putBounded(conversationId, offer) }
    }

    /** Removes and returns the offer the local decline answers; null if none is known. */
    fun takeIncomingOffer(conversationId: ConversationId): IncomingOffer? {
        while (true) {
            val current = incomingOffers.value
            val offer = current[conversationId] ?: return null
            if (incomingOffers.compareAndSet(current, current - conversationId)) return offer
        }
    }

    /**
     * True exactly once for a decline that names the own offer in [conversationId]: the offer is consumed, so a
     * duplicate or replayed signal for the same attempt finds nothing anymore.
     */
    fun consumeOwnOffer(conversationId: ConversationId, sessid: String): Boolean {
        while (true) {
            val current = ownOffers.value
            if (current[conversationId] != sessid) return false
            if (ownOffers.compareAndSet(current, current - conversationId)) return true
        }
    }

    fun notifyDeclinedByCallee(conversationId: ConversationId) {
        _declinedByCallee.tryEmit(conversationId)
    }

    private fun <V> Map<ConversationId, V>.putBounded(key: ConversationId, value: V): Map<ConversationId, V> {
        val withoutKey = this - key
        val trimmed = if (withoutKey.size >= maxEntries) withoutKey.entries.drop(withoutKey.size - maxEntries + 1)
            .associate { it.key to it.value } else withoutKey
        return trimmed + (key to value)
    }

    internal companion object {
        const val TYPE = "NOVA_REJECT"
        const val VERSION = 1
        private const val MAX_ENTRIES = 32
        private const val EVENT_BUFFER = 8
        private val OFFER_TYPES = setOf("SETUP", "CONFSTART")
        private val json = Json { ignoreUnknownKeys = true }

        fun encode(sessid: String): String =
            json.encodeToString(Signal.serializer(), Signal(type = TYPE, version = VERSION, sessid = sessid))

        /** The decline signal in [payload], or null if it is something else or cannot be read. */
        fun decodeSignal(payload: String): Signal? =
            runCatching { json.decodeFromString(Signal.serializer(), payload) }.getOrNull()?.takeIf { it.type == TYPE }

        /** The session id of an offer (SETUP or CONFSTART that is not an answer) in an AVS [payload], else null. */
        fun offerSessid(payload: String): String? = runCatching {
            json.decodeFromString(AvsMessage.serializer(), payload)
        }.getOrNull()?.takeIf { message ->
            message.type in OFFER_TYPES && (message.resp as? JsonPrimitive)?.booleanOrNull != true
        }?.sessid?.takeIf { it.isNotBlank() }
    }

    @Serializable
    data class Signal(
        val type: String? = null,
        @SerialName("nova_v") val version: Int? = null,
        val sessid: String? = null,
    )

    @Serializable
    private data class AvsMessage(
        val type: String? = null,
        val sessid: String? = null,
        val resp: JsonElement? = null,
    )
}
