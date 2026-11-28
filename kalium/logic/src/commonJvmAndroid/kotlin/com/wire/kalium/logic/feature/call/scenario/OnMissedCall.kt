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

package com.wire.kalium.logic.feature.call.scenario

import com.sun.jna.Pointer
import com.wire.kalium.calling.callbacks.MissedCallHandler
import com.wire.kalium.calling.types.Uint32_t
import com.wire.kalium.common.logger.callingLogger
import com.wire.kalium.logger.obfuscateId
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * AVS calls this on the calling thread when a 1:1 SETUP is older than the setup timeout.
 * It does not ring. The missed call is stored locally; the existing message pipeline notifies.
 *
 * AVS reports this while the event batch is still being processed, so an answer or reject from another
 * own client for the same call may follow a moment later. Storing waits [graceDelay] so that common case
 * is decided before anything is stored or notified; a later answer removes exactly this one message
 * (see [CallRepository.noteCallHandledOnAnotherSelfClient]). The delay is short so a process that is
 * stopped soon after waking up still stores a real missed call.
 */
internal class OnMissedCall(
    private val callRepository: CallRepository,
    private val scope: CoroutineScope,
    private val qualifiedIdMapper: QualifiedIdMapper,
    private val selfUserId: UserId,
    private val graceDelay: Duration = GRACE_DELAY,
) : MissedCallHandler {
    override fun onMissedCall(
        conversationId: String,
        messageTime: Uint32_t,
        userId: String,
        clientId: String?,
        isVideoCall: Boolean,
        arg: Pointer?
    ) {
        callingLogger.i(
            "[onMissedCall] -> conversationId: ${conversationId.obfuscateId()} | userId: ${userId.obfuscateId()} | video: $isVideoCall"
        )
        val qualifiedConversationId = qualifiedIdMapper.fromStringToQualifiedID(conversationId)
        val callerId = qualifiedIdMapper.fromStringToQualifiedID(userId)
        if (callerId == selfUserId) return
        // JNA builds this argument with IntegerType.setValue. The Kotlin value property stays 0.
        val missedAt = Instant.fromEpochSeconds(messageTime.toLong())
        scope.launch {
            delay(graceDelay)
            callRepository.persistMissedCall(qualifiedConversationId, callerId, missedAt)
        }
    }

    internal companion object {
        val GRACE_DELAY: Duration = 3.seconds
    }
}
