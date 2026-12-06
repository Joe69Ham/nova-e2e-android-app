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
import com.wire.kalium.logic.data.id.ConversationId

/**
 * "Mit Video" on an incoming video call (Design D, R9e): the camera must not start before the call is connected.
 * The choice is stored on that call only and is switched on once, when the call is ESTABLISHED.
 */
public fun interface RequestCameraOnConnectUseCase {
    /** Returns false if the call no longer rings or connects, or if [attemptId] is not that call's attempt. */
    public suspend operator fun invoke(conversationId: ConversationId, attemptId: String): Boolean
}

/** Withdraws the choice before the call is connected. */
public fun interface CancelCameraOnConnectUseCase {
    public suspend operator fun invoke(conversationId: ConversationId)
}

/** True exactly once, when the call is connected and "Mit Video" was chosen for exactly this call. */
public fun interface ConsumeCameraOnConnectUseCase {
    public suspend operator fun invoke(conversationId: ConversationId): Boolean
}

internal class RequestCameraOnConnectUseCaseImpl(private val callRepository: CallRepository) : RequestCameraOnConnectUseCase {
    override suspend fun invoke(conversationId: ConversationId, attemptId: String): Boolean =
        callRepository.requestCameraOnConnect(conversationId, attemptId)
}

internal class CancelCameraOnConnectUseCaseImpl(private val callRepository: CallRepository) : CancelCameraOnConnectUseCase {
    override suspend fun invoke(conversationId: ConversationId) = callRepository.cancelCameraOnConnect(conversationId)
}

internal class ConsumeCameraOnConnectUseCaseImpl(private val callRepository: CallRepository) : ConsumeCameraOnConnectUseCase {
    override suspend fun invoke(conversationId: ConversationId): Boolean = callRepository.consumeCameraOnConnect(conversationId)
}
