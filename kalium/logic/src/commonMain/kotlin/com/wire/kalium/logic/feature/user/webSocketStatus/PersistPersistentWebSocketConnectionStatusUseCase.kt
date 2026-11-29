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

import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.fold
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
        // The user decided, in one step with the change itself: the app must no longer turn the websocket off on its
        // own after native push recovered, nor force it on for an earlier failed fallback. The marker is cleared
        // first; if that fails the status is not written either, so a user setting is never marked as automatic.
        val cleared = pushTokenRepository.updateNativePushState<Unit> { state ->
            NativePushStateTransition(state.copy(webSocketAutoEnabled = false, webSocketFallbackPending = false), Unit)
        }
        if (cleared is Either.Left) {
            kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.LOCAL_STORAGE).e(
                "Failed to record that the user changed the persistent websocket, the status stays unchanged: ${cleared.value}"
            )
            return@withLock
        }
        sessionRepository.updatePersistentWebSocketStatus(userId, enabled).fold({
            kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.LOCAL_STORAGE).e(
                "DataNotFound when persisting web socket status  : $it"
            )
        }, {
            kaliumLogger.withFeatureId(KaliumLogger.Companion.ApplicationFlow.LOCAL_STORAGE).d(
                "Persistent WebSocket Connection Status Persisted successfully"
            )
        })
    }

}
