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

import com.wire.kalium.logic.data.call.CallMetadata
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallEndCause
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    /** Another own client answered (AVS) or answered/declined (calling signal) this call. */
    public val answeredElsewhere: Boolean,
    /** Wire decided this close is a missed call (the same decision that stores the missed-call entry). */
    public val storedAsMissed: Boolean,
) {
    /** The callee declined the own outgoing call with the Nova decline signal. */
    public val declinedByCallee: Boolean get() = endCause == NovaCallEndCause.DECLINED_BY_CALLEE
}

/**
 * Reads how a call attempt in a conversation ended. With [attemptId] it is exactly that attempt (the one a screen
 * observed), also after a newer attempt replaced it; null if that attempt is unknown. Without it, the latest attempt.
 */
public fun interface GetNovaCallEndInfoUseCase {
    public operator fun invoke(conversationId: ConversationId, attemptId: String?): NovaCallEndInfo?
}

/** Observes the same snapshot as [GetNovaCallEndInfoUseCase] as it changes, e.g. a later "handled elsewhere". */
public fun interface ObserveNovaCallEndInfoUseCase {
    public operator fun invoke(conversationId: ConversationId): Flow<NovaCallEndInfo?>
}

internal class GetNovaCallEndInfoUseCaseImpl(
    private val callRepository: CallRepository,
) : GetNovaCallEndInfoUseCase {
    // One read: every field belongs to this single immutable metadata value.
    override fun invoke(conversationId: ConversationId, attemptId: String?): NovaCallEndInfo? =
        if (attemptId == null) {
            callRepository.getCallMetadata(conversationId)
        } else {
            callRepository.getCallMetadataForAttempt(conversationId, attemptId)
        }?.toNovaCallEndInfo()
}

internal class ObserveNovaCallEndInfoUseCaseImpl(
    private val callRepository: CallRepository,
) : ObserveNovaCallEndInfoUseCase {
    override fun invoke(conversationId: ConversationId): Flow<NovaCallEndInfo?> =
        callRepository.observeCallMetadata(conversationId).map { it?.toNovaCallEndInfo() }.distinctUntilChanged()
}

private fun CallMetadata.toNovaCallEndInfo(): NovaCallEndInfo = NovaCallEndInfo(
    attemptId = novaAttemptId,
    conversationType = conversationType,
    callStatus = callStatus,
    callerId = callerId,
    establishedTime = novaFirstEstablishedTime ?: establishedTime,
    endCause = novaEndCause,
    localEnd = novaLocalEnd,
    endedTime = novaEndedTime,
    // Answered here by AVS's report, or answered/declined on another own client (calling signal): never missed.
    answeredElsewhere = callAnsweredElsewhere || novaEndCause == NovaCallEndCause.ANSWERED_ELSEWHERE || novaHandledElsewhere,
    storedAsMissed = novaStoredAsMissed,
)
