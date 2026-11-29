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

package com.wire.kalium.logic.feature.user.webSocketStatus

import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.getOrNull
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logger.KaliumLogger
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * This use case is responsible for persisting the persistent web socket connection status of the current user.
 */
public interface PersistPersistentWebSocketConnectionStatusUseCase {
    /**
     * @param enabled true if the persistent web socket connection should be enabled, false otherwise
     */
    public suspend operator fun invoke(enabled: Boolean)
}

internal class PersistPersistentWebSocketConnectionStatusUseCaseImpl(
    private val userId: UserId,
    private val sessionRepository: SessionRepository,
    private val pushTokenRepository: PushTokenRepository,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) : PersistPersistentWebSocketConnectionStatusUseCase {
    override suspend operator fun invoke(enabled: Boolean) = webSocketLock.withLock {
        val logger = kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.LOCAL_STORAGE)
        // The user decided: the app must no longer turn the websocket off on its own after native push recovered, nor
        // force it on for an earlier failed fallback. The choice is recorded first, together with forgetting those
        // claims; if the status write below fails, the next start writes it (finishWebSocketSetting).
        val revision = pushTokenRepository.updateNativePushState { state ->
            val recorded = state.withWebSocketSetting(enabled, byMdm = false)
            NativePushStateTransition(recorded, recorded.webSocketSettingRevision)
        }.getOrElse { failure ->
            // Nothing recorded. Writing the status is still safe if the app claims nothing that could undo it later.
            val state = pushTokenRepository.getNativePushState().getOrNull()
            if (state == null || state.hasWebSocketClaim) {
                logger.e("Failed to record the user's websocket setting, the status stays unchanged: $failure")
                return@withLock
            }
            logger.w("Failed to record the user's websocket setting, writing it without a record: $failure")
            null
        }
        sessionRepository.updatePersistentWebSocketStatus(userId, enabled).fold({
            logger.e("Failed to persist the web socket status, retrying on the next start if it was recorded: $it")
        }, {
            logger.d("Persistent WebSocket Connection Status Persisted successfully")
            revision?.let { written ->
                pushTokenRepository.forgetWebSocketTarget(written)
                    .onFailure { logger.e("Failed to forget the written websocket setting, written again on the next start: $it") }
            }
            Unit
        })
        Unit
    }
}
