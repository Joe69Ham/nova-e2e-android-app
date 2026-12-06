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

package com.wire.kalium.logic.feature.call.usecase

import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import kotlin.time.Instant

/**
 * What the Nova end screen needs to know about the last call in a conversation, read once when a call screen
 * sees that call close. The call metadata stays in memory after the call ended, until the next call there.
 */
public data class NovaCallEndInfo(
    public val conversationType: Conversation.Type,
    public val callStatus: CallStatus,
    public val callerId: QualifiedID,
    /** Set when the call reached ESTABLISHED; null if it never connected. */
    public val establishedTime: Instant?,
    /** AVS closed the call because another own client answered it. */
    public val answeredElsewhere: Boolean,
    /** The callee declined the own outgoing call with the Nova decline signal. */
    public val declinedByCallee: Boolean,
)

/** Reads how the last call in a conversation ended, or null if this client has no call there. */
public fun interface GetNovaCallEndInfoUseCase {
    public operator fun invoke(conversationId: ConversationId): NovaCallEndInfo?
}

internal class GetNovaCallEndInfoUseCaseImpl(
    private val callRepository: CallRepository,
) : GetNovaCallEndInfoUseCase {
    override fun invoke(conversationId: ConversationId): NovaCallEndInfo? =
        callRepository.getCallMetadata(conversationId)?.let { metadata ->
            NovaCallEndInfo(
                conversationType = metadata.conversationType,
                callStatus = metadata.callStatus,
                callerId = metadata.callerId,
                establishedTime = metadata.establishedTime,
                answeredElsewhere = metadata.callAnsweredElsewhere,
                declinedByCallee = conversationId in callRepository.novaCallDecline.declinedByCallee.value,
            )
        }
}
