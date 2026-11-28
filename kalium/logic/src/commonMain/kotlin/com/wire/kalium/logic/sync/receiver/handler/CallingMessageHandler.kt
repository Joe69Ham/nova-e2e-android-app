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

            else -> {
                callManager.value.onCallingMessageReceived(message = message, content = content)
                noteForMissedCallCheck(message, content, targetConversationId)
            }
        }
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
            val sessionId = (signal.sessid as? JsonPrimitive)?.takeIf { it.isString }?.content
            val fromSelfUser = message.senderUserId == selfUserId
            when {
                !fromSelfUser && signal.type == SETUP_TYPE && !isAnswer ->
                    callRepository.noteIncomingCallSetup(conversationId, message.senderUserId, message.date, sessionId)

                fromSelfUser && ((signal.type == SETUP_TYPE && isAnswer) || signal.type == REJECT_TYPE) -> {
                    val selfClientId = currentClientIdProvider().getOrNull() ?: return
                    if (message.senderClientId == selfClientId) return
                    callingLogger.i("$tagWithUserId: Call answered or rejected on another own client")
                    callRepository.noteCallHandledOnAnotherSelfClient(conversationId, message.date, sessionId)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            callingLogger.w("$tagWithUserId: Missed-call check skipped for a calling message: ${e::class.simpleName}")
        }
    }

    /** Only what the missed-call check needs; `resp` and `sessid` stay raw so no value can fail decoding. */
    @Serializable
    private data class CallSignal(
        val type: String? = null,
        val resp: JsonElement? = null,
        val sessid: JsonElement? = null,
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
