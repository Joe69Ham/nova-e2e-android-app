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
import kotlinx.coroutines.launch
import kotlin.time.Instant

/**
 * AVS calls this on the calling thread when a 1:1 SETUP is older than the setup timeout.
 * It does not ring. The missed call is stored locally; the existing message pipeline notifies.
 */
internal class OnMissedCall(
    private val callRepository: CallRepository,
    private val scope: CoroutineScope,
    private val qualifiedIdMapper: QualifiedIdMapper,
    private val selfUserId: UserId,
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
        callRepository.notePendingMissedCall(qualifiedConversationId, callerId, missedAt)
        scope.launch {
            callRepository.persistMissedCall(qualifiedConversationId, callerId, missedAt)
        }
    }
}
