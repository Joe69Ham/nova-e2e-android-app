/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import com.wire.kalium.logic.data.user.OtherUserMinimized
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.data.user.type.UserType
import com.wire.kalium.logic.data.user.type.UserTypeInfo
import kotlin.time.Instant

class CallMetadataProfile(
    data: Map<ConversationId, CallMetadata> = emptyMap()
) : Map<ConversationId, CallMetadata> by data {
    fun plus(conversationId: ConversationId, metadata: CallMetadata) = CallMetadataProfile(this + (conversationId to metadata))
}

data class CallMetadata(
    val callerId: QualifiedID,
    val isMuted: Boolean,
    val isCameraOn: Boolean,
    val isCbrEnabled: Boolean,
    val conversationName: String?,
    val conversationType: Conversation.Type,
    val callerName: String?,
    val callerTeamName: String?,
    val establishedTime: Instant? = null,
    val callStatus: CallStatus,
    val callAnsweredElsewhere: Boolean = false,
    val participants: List<ParticipantMinimized> = emptyList(),
    val maxParticipants: Int = 0, // Was used for tracking
    val protocol: Conversation.ProtocolInfo,
    val activeSpeakers: Map<UserId, List<String>> = mapOf(),
    val users: List<OtherUserMinimized> = listOf(),
    val screenShareMetadata: CallScreenSharingMetadata = CallScreenSharingMetadata(),
    val handState: CallHandState? = null,
    /** Nova: identity of this call attempt (the call row id written when the attempt was created). */
    val novaAttemptId: String? = null,
    /** Nova: the first time this attempt reached ESTABLISHED; a later ESTABLISHED (reconnect) keeps it. */
    val novaFirstEstablishedTime: Instant? = null,
    /** Nova: why this attempt ended; the first recorded cause wins. */
    val novaEndCause: NovaCallEndCause? = null,
    /** Nova: this client ended or rejected the attempt itself (hang-up, decline, notification, Telecom). */
    val novaLocalEnd: Boolean = false,
    /** Nova: when the end cause was recorded. */
    val novaEndedTime: Instant? = null,
    /** Nova: Wire's missed-call decision for this attempt (OnCloseCall, the same one that stores the entry). */
    val novaStoredAsMissed: Boolean = false,
    /** Nova: another own client answered or declined exactly this incoming attempt (calling signal). */
    val novaHandledElsewhere: Boolean = false,
    /** Nova: the second of the caller's SETUP this incoming attempt belongs to (links the attempt to that offer). */
    val novaSetupEpochSeconds: Long? = null,
) {
    fun getFullParticipants(): List<Participant> = participants.map { participant ->
        val user = users.firstOrNull { it.id == participant.userId }
        val isSpeaking = (activeSpeakers[participant.userId]?.contains(participant.clientId) ?: false) && !participant.isMuted
        Participant(
            id = participant.id,
            clientId = participant.clientId,
            name = user?.name,
            isMuted = participant.isMuted,
            isCameraOn = participant.isCameraOn,
            isSpeaking = isSpeaking,
            isSharingScreen = participant.isSharingScreen,
            hasEstablishedAudio = participant.hasEstablishedAudio,
            avatarAssetId = user?.completePicture,
            userType = user?.userType ?: UserTypeInfo.Regular(UserType.NONE),
            accentId = user?.accentId ?: 0,
            isVideoPaused = participant.isVideoPaused
        )
    }
}

/** Nova: why a call attempt ended, as far as the end screen needs it. */
enum class NovaCallEndCause {
    /** AVS TIMEOUT or TIMEOUT_ECONN: nobody answered in time. */
    TIMEOUT,

    /** AVS CANCELLED: the caller cancelled before it was answered. */
    CANCELLED,

    /** AVS NORMAL: a normal hang-up. */
    NORMAL,

    /** The callee declined the own outgoing call with the Nova decline signal. */
    DECLINED_BY_CALLEE,

    /** AVS REJECTED, or this client rejected the call. */
    REJECTED,

    /** Another own client answered it. */
    ANSWERED_ELSEWHERE,

    /** This client ended it (hang-up, notification, Telecom, MLS reset). */
    LOCAL,

    /** AVS ERROR, LOST_MEDIA, IOERROR, DATA_CHANNEL, UNKNOWN or STILL_ONGOING. */
    ERROR,
}

/**
 * [activeScreenShares] - map of user ids that share screen with the start timestamp
 * [completedScreenShareDurationInMillis] - total time of already ended screen shares in milliseconds
 * [uniqueSharingUsers] - set of users that were sharing a screen at least once
 */
data class CallScreenSharingMetadata(
    val activeScreenShares: Map<QualifiedID, Instant> = emptyMap(),
    val completedScreenShareDurationInMillis: Long = 0L,
    val uniqueSharingUsers: Set<String> = emptySet()
)
