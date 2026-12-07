/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
 * Nova E2E changes: Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.kalium.logic.sync.receiver.handler

import com.wire.kalium.common.functional.getOrNull
import com.wire.kalium.common.logger.callingLogger
import com.wire.kalium.logic.data.call.CallModerationAction
import com.wire.kalium.logic.data.call.CallModerationActionsRepository
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallDecline
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.conversation.ConversationRepository
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.CurrentClientIdProvider
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.message.MessageContent
import com.wire.kalium.logic.data.message.decodeCallingValue
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.CallManager
import com.wire.kalium.logic.feature.call.ShouldRemoteMuteChecker
import com.wire.kalium.logic.feature.call.ShouldRemoteMuteCheckerImpl
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal interface CallingMessageHandler {
    suspend fun handle(message: Message.Signaling, content: MessageContent.Calling)
}

@Suppress("LongParameterList")
internal class CallingMessageHandlerImpl internal constructor(
    private val selfUserId: UserId,
    private val currentClientIdProvider: CurrentClientIdProvider,
    private val callManager: Lazy<CallManager>,
    private val conversationRepository: ConversationRepository,
    private val callModerationActionsRepository: CallModerationActionsRepository,
    private val muteCall: MuteCallUseCase,
    private val callRepository: CallRepository,
    private val shouldRemoteMuteChecker: ShouldRemoteMuteChecker = ShouldRemoteMuteCheckerImpl(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : CallingMessageHandler {
    private val tagWithUserId = "$TAG(${selfUserId.toLogString()})"

    override suspend fun handle(message: Message.Signaling, content: MessageContent.Calling) {
        val targetConversationId = if (message.isSelfMessage) {
            content.conversationId ?: message.conversationId
        } else {
            message.conversationId
        }
        val callingValue = content.decodeCallingValue(json).getOrNull() ?: return
        when (callingValue.type) {
            REMOTE_MUTE_TYPE -> handleRemoteMuteMessage(
                message = message,
                targetConversationId = targetConversationId,
                callingValue = callingValue
            )

            // Nova-only; never handed to AVS, whatever the outcome.
            NovaCallDecline.TYPE -> handleNovaDecline(message, content, targetConversationId)

            else -> {
                // Before AVS: its incoming callback may already make the call declinable.
                noteForNovaDecline(message, content, targetConversationId)
                callManager.value.onCallingMessageReceived(message = message, content = content)
                noteForMissedCallCheck(message, content, targetConversationId)
            }
        }
    }

    /** Remembers an offer from another user's client, so a local decline can name exactly that attempt. */
    private fun noteForNovaDecline(message: Message.Signaling, content: MessageContent.Calling, conversationId: ConversationId) {
        if (message.isSelfMessage || message.senderUserId == selfUserId) return
        val sessid = NovaCallDecline.offerSessid(content.value) ?: return
        callingLogger.i("$tagWithUserId: Nova: incoming offer noted, type=${NovaCallDecline.messageType(content.value)}")
        callRepository.novaCallDecline.onIncomingOffer(
            conversationId,
            NovaCallDecline.IncomingOffer(message.senderUserId, message.senderClientId, sessid, message.date)
        )
    }

    /**
     * The callee declined. Ends the own outgoing 1:1 call only if the sender is the other member of that 1:1,
     * the signal names this client's current offer and the call is still ringing (NOVA-REJECT-SCHEMA v1).
     * The final check and the end run under the call's lock, the same lock an answer (ANSWERED) and a new
     * attempt (createCall) take, so exactly one of them wins; CLOSED cannot be overwritten. Else: ignored.
     */
    @Suppress("ReturnCount")
    private suspend fun handleNovaDecline(
        message: Message.Signaling,
        content: MessageContent.Calling,
        conversationId: ConversationId,
    ) {
        val signal = NovaCallDecline.decodeSignal(content.value)
        val sessid = signal?.sessid?.takeIf { it.isNotBlank() }
        if (signal == null || sessid == null || !signal.isVersion1) {
            callingLogger.i("$tagWithUserId: Nova decline ignored: unsupported or incomplete")
            return
        }
        if (message.isSelfMessage || message.senderUserId == selfUserId) return
        val call = callRepository.getCallMetadata(conversationId)
        if (call == null || call.conversationType != Conversation.Type.OneOnOne || call.callerId != selfUserId) {
            callingLogger.i("$tagWithUserId: Nova decline ignored: no own 1:1 call")
            return
        }
        val members = conversationRepository.getConversationMembers(conversationId).getOrNull()?.toSet()
        if (members != setOf(selfUserId, message.senderUserId)) {
            callingLogger.i("$tagWithUserId: Nova decline ignored: sender is not the other member")
            return
        }
        // Offer, ringing state, reason and the native end are checked and applied in one step under the call's
        // lock, so an answer or a new attempt in this conversation cannot slip in between.
        val ended = callRepository.endOwnRingingCallForNovaDecline(conversationId, sessid) {
            callManager.value.endCall(conversationId)
        }
        if (!ended) {
            callingLogger.i("$tagWithUserId: Nova decline ignored: not the current ringing attempt")
            return
        }
        callingLogger.i("$tagWithUserId: Nova decline accepted, ringing call ended")
    }

    /**
     * Feeds the missed-call check after the message already went to AVS, so it can neither delay nor block
     * the call signal. Incoming SETUP offers are remembered; an answer (SETUP with resp true) or REJECT from
     * another own client marks that call as handled, so a late AVS missed report for it is not shown.
     * In-memory only, no database, no lock; any failure is logged and ignored.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun noteForMissedCallCheck(
        message: Message.Signaling,
        content: MessageContent.Calling,
        conversationId: ConversationId,
    ) {
        try {
            val signal = json.decodeFromString(CallSignal.serializer(), content.value)
            val isAnswer = (signal.resp as? JsonPrimitive)?.booleanOrNull == true
            val fromSelfUser = message.senderUserId == selfUserId
            when {
                !fromSelfUser && signal.type == SETUP_TYPE && !isAnswer ->
                    callRepository.noteIncomingCallSetup(conversationId, message.senderUserId, message.date)

                fromSelfUser && ((signal.type == SETUP_TYPE && isAnswer) || signal.type == REJECT_TYPE) -> {
                    val selfClientId = currentClientIdProvider().getOrNull() ?: return
                    if (message.senderClientId == selfClientId) return
                    callingLogger.i("$tagWithUserId: Call answered or rejected on another own client")
                    callRepository.noteCallHandledOnAnotherSelfClient(conversationId, message.date)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            callingLogger.w("$tagWithUserId: Missed-call check skipped for a calling message: ${e::class.simpleName}")
        }
    }

    /** Only what the missed-call check needs; `resp` stays raw so no value of it can fail decoding. */
    @Serializable
    private data class CallSignal(
        val type: String? = null,
        val resp: JsonElement? = null,
    )

    private suspend fun handleRemoteMuteMessage(
        message: Message.Signaling,
        targetConversationId: ConversationId,
        callingValue: MessageContent.Calling.CallingValue
    ) {
        val clientId = currentClientIdProvider().getOrNull()
        if (clientId == null) {
            callingLogger.e("$tagWithUserId: Current client ID is not available. Cannot process calling $REMOTE_MUTE_TYPE message.")
            return
        }

        val isSenderAdmin = conversationRepository
            .isConversationMemberAdmin(targetConversationId, message.senderUserId)
            .getOrNull() ?: false
        val shouldRemoteMute = shouldRemoteMuteChecker.check(
            isSenderAdmin = isSenderAdmin,
            selfUserId = selfUserId,
            selfClientId = clientId.value,
            targets = callingValue.targets
        )
        callingLogger.i("$tagWithUserId: Calling $REMOTE_MUTE_TYPE message received for conversationId: $targetConversationId.")
        if (shouldRemoteMute) {
            muteCall(targetConversationId, true)
            callModerationActionsRepository.addAction(
                conversationId = targetConversationId,
                callModerationAction = CallModerationAction(message.id, message.senderUserId, CallModerationAction.Type.MUTED)
            )
        }
    }

    internal companion object {
        internal const val TAG = "CallingMessageHandler"
        internal const val REMOTE_MUTE_TYPE = "REMOTEMUTE"
        internal const val SETUP_TYPE = "SETUP"
        internal const val REJECT_TYPE = "REJECT"
    }
}
