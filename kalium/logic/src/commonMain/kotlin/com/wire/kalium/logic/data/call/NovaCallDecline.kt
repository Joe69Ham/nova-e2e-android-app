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

import com.wire.kalium.common.logger.callingLogger
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.time.Instant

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
/** Result of the callee's claim: whether this decline ended the ringing, and the offer to name, if known. */
internal data class RejectClaim(val claimed: Boolean, val offer: NovaCallDecline.IncomingOffer?)

internal class NovaCallDecline(private val maxEntries: Int = MAX_ENTRIES) {

    /** The newest offer received in a conversation: who sent it, from which client, when, and its session id. */
    data class IncomingOffer(val callerId: UserId, val callerClientId: ClientId, val sessid: String, val time: Instant)

    private data class OwnOffers(
        val current: Map<ConversationId, String> = emptyMap(),
        /** Session ids already declined, so AVS re-sending the same offer cannot arm it again. */
        val consumed: List<String> = emptyList(),
    )

    private val ownOffers = MutableStateFlow(OwnOffers())
    /** The last few offers received per conversation; the one AVS rings for is picked by client and time. */
    private val incomingOffers = MutableStateFlow<Map<ConversationId, List<IncomingOffer>>>(emptyMap())
    private val _declinedByCallee = MutableStateFlow<Set<ConversationId>>(emptySet())
    /** Set synchronously from the AVS answered callback, before the ANSWERED status coroutine runs. */
    private val nativelyAnswered = MutableStateFlow<Set<ConversationId>>(emptySet())
    /** What AVS is ringing for, set synchronously from the AVS incoming callback. */
    private val ringingFrom = MutableStateFlow<Map<ConversationId, Ringing>>(emptyMap())

    /** AVS's identity of a ringing call: caller, caller client and the second of the SETUP message (msg_time). */
    private data class Ringing(val userId: UserId, val clientId: ClientId, val messageEpochSeconds: Long)

    /**
     * Conversations whose last own outgoing call the callee declined with a valid Nova signal. Kept until the
     * next own call starts there, so a screen that subscribes late still sees the reason.
     */
    val declinedByCallee: StateFlow<Set<ConversationId>> = _declinedByCallee.asStateFlow()

    /**
     * A call is being created in [conversationId]. The previous decline no longer describes it; for a new own
     * call ([isOwnOutgoing]) the previous attempt's offer is forgotten too.
     */
    fun onCallCreated(conversationId: ConversationId, isOwnOutgoing: Boolean) {
        if (isOwnOutgoing) {
            // Retire the previous attempt's offer: a late send callback of it must not make it current again.
            ownOffers.update { offers ->
                val previous = offers.current[conversationId]
                OwnOffers(
                    current = offers.current - conversationId,
                    consumed = (if (previous != null) offers.consumed + previous else offers.consumed).takeLast(maxEntries),
                )
            }
            nativelyAnswered.update { it - conversationId }
        }
        _declinedByCallee.update { it - conversationId }
    }

    /** AVS reported that the own outgoing call in [conversationId] was answered. Called on the AVS thread. */
    fun onNativeAnswered(conversationId: ConversationId) {
        nativelyAnswered.update { it + conversationId }
    }

    fun isNativelyAnswered(conversationId: ConversationId): Boolean = conversationId in nativelyAnswered.value

    /**
     * AVS started ringing in [conversationId] for [userId]'s client [clientId]; [messageEpochSeconds] is the
     * msg_time AVS reports, i.e. the second of the offer message kalium handed to it. Called on the AVS thread.
     */
    fun onNativeRinging(conversationId: ConversationId, userId: UserId, clientId: ClientId, messageEpochSeconds: Long) {
        ringingFrom.update { it.putBounded(conversationId, Ringing(userId, clientId, messageEpochSeconds)) }
    }

    /**
     * Takes the offer of exactly the attempt AVS is ringing for: same user, same client and same message second.
     * If none or more than one offer fits, returns null and the decline stays a plain AVS reject (the caller then
     * rings until its timeout), which is the safe side.
     */
    fun takeRingingOffer(conversationId: ConversationId): IncomingOffer? {
        val ringing = ringingFrom.value[conversationId]
        if (ringing == null) {
            callingLogger.i("[NovaCallDecline] no decline signal: AVS ringing identity unknown")
            return null
        }
        while (true) {
            val current = incomingOffers.value
            val offers = current[conversationId].orEmpty()
            val matching = offers.filter {
                it.callerId == ringing.userId && it.callerClientId == ringing.clientId &&
                        it.time.epochSeconds == ringing.messageEpochSeconds
            }
            val offer = matching.singleOrNull()
            if (offer == null) {
                // Diagnosis without ids: which part of the binding did not match.
                val summary = offers.joinToString { o ->
                    "user=${o.callerId == ringing.userId} client=${o.callerClientId == ringing.clientId} " +
                        "secondDelta=${o.time.epochSeconds - ringing.messageEpochSeconds}"
                }
                callingLogger.i("[NovaCallDecline] no decline signal: ${matching.size} matches of ${offers.size} [$summary]")
                return null
            }
            if (incomingOffers.compareAndSet(current, current - conversationId)) return offer
        }
    }

    /** This client sent an offer (SETUP or CONFSTART, not an answer) with [sessid] in [conversationId]. */
    fun onOwnOffer(conversationId: ConversationId, sessid: String) {
        ownOffers.update { offers ->
            if (sessid in offers.consumed) offers else offers.copy(current = offers.current.putBounded(conversationId, sessid))
        }
    }

    /** An offer from another user's client arrived in [conversationId]. */
    fun onIncomingOffer(conversationId: ConversationId, offer: IncomingOffer) {
        incomingOffers.update { offers ->
            // The same offer delivered twice must not make the match ambiguous.
            val known = offers[conversationId].orEmpty().filterNot { it.sessid == offer.sessid && it.callerClientId == offer.callerClientId }
            offers.putBounded(conversationId, (known + offer).takeLast(OFFERS_PER_CONVERSATION))
        }
    }

    /**
     * True exactly once for a decline that names the current own offer in [conversationId]: the offer is
     * consumed and remembered, so a duplicate, a replay or a re-sent offer cannot match again.
     */
    fun consumeOwnOffer(conversationId: ConversationId, sessid: String): Boolean {
        while (true) {
            val offers = ownOffers.value
            if (offers.current[conversationId] != sessid) return false
            val next = OwnOffers(current = offers.current - conversationId, consumed = (offers.consumed + sessid).takeLast(maxEntries))
            if (ownOffers.compareAndSet(offers, next)) return true
        }
    }

    /** Records the reason before the native cleanup runs, so nothing later can replace it. */
    fun markDeclinedByCallee(conversationId: ConversationId) {
        _declinedByCallee.update { it + conversationId }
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
        private const val OFFERS_PER_CONVERSATION = 4
        private const val MAX_TYPE_LOG_LENGTH = 16
        private val OFFER_TYPES = setOf("SETUP", "CONFSTART")
        private val json = Json { ignoreUnknownKeys = true }

        fun encode(sessid: String): String =
            json.encodeToString(Signal.serializer(), Signal(type = TYPE, version = JsonPrimitive(VERSION), sessid = sessid))

        /** The decline signal in [payload], or null if it is something else or cannot be read. */
        fun decodeSignal(payload: String): Signal? =
            runCatching { json.decodeFromString(Signal.serializer(), payload) }.getOrNull()?.takeIf { it.type == TYPE }

        /** Only the calling message type (e.g. SETUP, CONFSTART), for logs; never the content. */
        fun messageType(payload: String): String? = runCatching {
            json.decodeFromString(AvsMessage.serializer(), payload)
        }.getOrNull()?.type?.take(MAX_TYPE_LOG_LENGTH)

        /** The session id of an offer (SETUP or CONFSTART that is not an answer) in an AVS [payload], else null. */
        fun offerSessid(payload: String): String? = runCatching {
            json.decodeFromString(AvsMessage.serializer(), payload)
        }.getOrNull()?.takeIf { message ->
            // Only a missing resp or the JSON boolean false marks an offer; anything else is not trusted.
            message.type in OFFER_TYPES && (message.resp == null || message.resp == JsonPrimitive(false))
        }?.sessid?.takeIf { it.isNotBlank() }
    }

    @Serializable
    data class Signal(
        val type: String? = null,
        /** Kept raw: only an unquoted JSON number counts, never "1". */
        @SerialName("nova_v") val version: JsonElement? = null,
        val sessid: String? = null,
    ) {
        val isVersion1: Boolean
            get() = (version as? JsonPrimitive)?.let { !it.isString && it.intOrNull == VERSION } == true
    }

    @Serializable
    private data class AvsMessage(
        val type: String? = null,
        val sessid: String? = null,
        val resp: JsonElement? = null,
    )
}
