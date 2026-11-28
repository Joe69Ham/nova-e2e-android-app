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
import kotlinx.serialization.json.Json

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
        clearMissedCallHandledOnAnotherClient(message, callingValue, targetConversationId)
        when (callingValue.type) {
            REMOTE_MUTE_TYPE -> handleRemoteMuteMessage(
                message = message,
                targetConversationId = targetConversationId,
                callingValue = callingValue
            )

            else -> callManager.value.onCallingMessageReceived(message = message, content = content)
        }
    }

    private suspend fun clearMissedCallHandledOnAnotherClient(
        message: Message.Signaling,
        callingValue: MessageContent.Calling.CallingValue,
        conversationId: ConversationId,
    ) {
        if (message.senderUserId != selfUserId) return
        val selfClientId = currentClientIdProvider().getOrNull() ?: run {
            callingLogger.w("$TAG: This client is unknown, so an own answer or reject is left untouched")
            return
        }
        if (message.senderClientId == selfClientId) return
        val handledOnAnotherClient = when (callingValue.type) {
            SETUP_TYPE -> callingValue.resp == true
            REJECT_TYPE -> true
            else -> false
        }
        if (!handledOnAnotherClient) return
        callingLogger.i("$TAG: Own call signal from another client. Clearing the matching missed call.")
        callRepository.retractMissedCallHandledOnAnotherClient(conversationId, message.date)
    }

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
