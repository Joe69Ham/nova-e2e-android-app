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

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.isRight
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import kotlinx.coroutines.sync.Mutex

/**
 * Serializes every change of the persistent websocket status that has to stay consistent with who made it: the user
 * (PersistPersistentWebSocketConnectionStatusUseCase), MDM (SetPersistentWebSocketForAllUsersUseCase) and the
 * native push fallback (PushTokenUpdater).
 *
 * Lock order: this lock first, then the notification token save lock, then the native push state of an account
 * (PushTokenRepository.updateNativePushState).
 */
internal object PersistentWebSocketStatusLock {
    val mutex: Mutex = Mutex()
}

/**
 * A user or MDM setting of the persistent websocket: forgets every claim of the app (marker, pending fallback) and
 * records [enabled] as the target, in one write before the status itself. If the status write fails or the process
 * dies before it, [finishWebSocketSetting] writes the target later; the app never acts on its own meanwhile.
 */
internal fun NativePushState.withWebSocketSetting(enabled: Boolean, byMdm: Boolean): NativePushState = copy(
    webSocketAutoEnabled = false,
    webSocketFallbackPending = false,
    webSocketTarget = enabled,
    // A user choice replaces an earlier MDM value (the app only offers it while MDM does not enforce anything).
    webSocketMdm = if (byMdm) enabled else null,
    // The user's own choice holds until the user changes it again; MDM does not decide it for them.
    webSocketUserOff = if (byMdm) webSocketUserOff else !enabled,
    webSocketSettingRevision = webSocketSettingRevision + 1,
)

/**
 * The app must not turn the persistent websocket on by itself: MDM set it.
 *
 * Nova E2E (02.12.2026, Joe, Wire-Vergleich Nr. 12): a user "off" no longer blocks the fallback after `app-not-found`,
 * otherwise nothing arrives at all. The websocket the app turned on is marked automatic and goes off again once native
 * push works, so the user's own setting applies again; no hint is shown.
 */
internal val NativePushState.blocksAutomaticWebSocket: Boolean
    get() = webSocketMdm != null

/** Something the app or an unfinished setting would still do with the websocket of this account. */
internal val NativePushState.hasWebSocketClaim: Boolean
    get() = webSocketAutoEnabled || webSocketFallbackPending || webSocketTarget != null

/** Forgets the target of the setting with [revision] once its status was written. */
internal suspend fun PushTokenRepository.forgetWebSocketTarget(revision: Long): Either<StorageFailure, Unit> =
    updateNativePushState { state ->
        val written = state.webSocketTarget != null && state.webSocketSettingRevision == revision
        NativePushStateTransition(if (written) state.copy(webSocketTarget = null) else null, Unit)
    }

/**
 * Must run inside [PersistentWebSocketStatusLock]. Writes a user or MDM target that was recorded but maybe not written
 * (failed write, process death), then forgets it.
 * @return `true` if no target is left, so the app may act on the websocket
 */
internal suspend fun finishWebSocketSetting(
    pushTokenRepository: PushTokenRepository,
    sessionRepository: SessionRepository,
    userId: UserId,
): Boolean {
    val state = pushTokenRepository.getNativePushState().getOrElse {
        kaliumLogger.e("Failed to read the native push state for an unfinished websocket setting: $it")
        return false
    }
    val target = state.webSocketTarget ?: return true
    sessionRepository.updatePersistentWebSocketStatus(userId, target).onFailure {
        kaliumLogger.e("Failed to write the websocket setting of the user or MDM, retrying later: $it")
        return false
    }
    return pushTokenRepository.forgetWebSocketTarget(state.webSocketSettingRevision)
        .onFailure { kaliumLogger.e("Failed to forget the written websocket setting: $it") }
        .isRight()
}
