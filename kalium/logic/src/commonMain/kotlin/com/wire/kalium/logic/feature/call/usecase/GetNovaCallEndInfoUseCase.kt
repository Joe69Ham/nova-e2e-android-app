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
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import kotlin.time.Instant

/**
 * What the Nova end screen needs to know about the last call attempt in a conversation. All fields come from one
 * read of the same in-memory metadata entry, so they always describe the same attempt. The entry stays after the
 * call ended, until the next attempt in that conversation replaces it.
 */
public data class NovaCallEndInfo(
    /** Identity of the attempt (its call row id); a new attempt has a new id. Null for very old entries. */
    public val attemptId: String?,
    public val conversationType: Conversation.Type,
    public val callStatus: CallStatus,
    public val callerId: QualifiedID,
    /** The first time this attempt reached ESTABLISHED; null if it never connected. A reconnect keeps it. */
    public val establishedTime: Instant?,
    /** Why the attempt ended; null while it has not ended (or the end was not recorded). */
    public val endCause: NovaCallEndCause?,
    /** This client ended or rejected the attempt itself. */
    public val localEnd: Boolean,
    /** When the end cause was recorded; null while running. */
    public val endedTime: Instant?,
    /** AVS closed the call because another own client answered it. */
    public val answeredElsewhere: Boolean,
    /** Wire decided this close is a missed call (the same decision that stores the missed-call entry). */
    public val storedAsMissed: Boolean,
) {
    /** The callee declined the own outgoing call with the Nova decline signal. */
    public val declinedByCallee: Boolean get() = endCause == NovaCallEndCause.DECLINED_BY_CALLEE
}

/** Reads how the last call attempt in a conversation ended, or null if this client has no call there. */
public fun interface GetNovaCallEndInfoUseCase {
    public operator fun invoke(conversationId: ConversationId): NovaCallEndInfo?
}

internal class GetNovaCallEndInfoUseCaseImpl(
    private val callRepository: CallRepository,
) : GetNovaCallEndInfoUseCase {
    override fun invoke(conversationId: ConversationId): NovaCallEndInfo? =
        // One read: every field below belongs to this single immutable metadata value.
        callRepository.getCallMetadata(conversationId)?.let { metadata ->
            NovaCallEndInfo(
                attemptId = metadata.novaAttemptId,
                conversationType = metadata.conversationType,
                callStatus = metadata.callStatus,
                callerId = metadata.callerId,
                establishedTime = metadata.novaFirstEstablishedTime ?: metadata.establishedTime,
                endCause = metadata.novaEndCause,
                localEnd = metadata.novaLocalEnd,
                endedTime = metadata.novaEndedTime,
                answeredElsewhere = metadata.callAnsweredElsewhere ||
                    metadata.novaEndCause == NovaCallEndCause.ANSWERED_ELSEWHERE,
                storedAsMissed = metadata.novaStoredAsMissed,
            )
        }
}
