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
 * (PersistPersistentWebSocketConnectionStatusUseCase), MDM (SetPersistentWebSocketForAllUsersUseCase), the build
 * default (AlignPersistentWebSocketWithBuildDefaultUseCase) and the native push fallback (PushTokenUpdater).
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
    webSocketTargetByBuildDefault = false,
    // A user choice replaces an earlier MDM value (the app only offers it while MDM does not enforce anything).
    webSocketMdm = if (byMdm) enabled else null,
    // The user's own choice holds until the user changes it again; MDM does not decide it for them.
    webSocketUserOff = if (byMdm) webSocketUserOff else !enabled,
    webSocketSettingRevision = webSocketSettingRevision + 1,
)

/**
 * The build default forces the persistent websocket on (the switch is fixed "on"): records "on" as the target, in one
 * write before the status itself, like [withWebSocketSetting], marked as [NativePushState.webSocketTargetByBuildDefault]
 * (written later only while the build default still forces the websocket, see [finishWebSocketSetting]). It is neither
 * MDM nor a user choice: a user "off" ([NativePushState.webSocketUserOff]) is kept, and so are the app's own markers
 * ([NativePushState.webSocketAutoEnabled], [NativePushState.webSocketFallbackPending]). Under the fixed build default
 * they are only ignored, so a later build without it behaves as before: it never turns the websocket on again for a
 * user who turned it off. Forced only at runtime, the markers are forgotten only once the status "on" was written,
 * together with the target ([forgetWebSocketTarget] with `alsoForgetAppMarkers`, same revision check): if the status
 * write fails, the target is dropped at the next start without the fixed build value and the markers (e.g. a pending
 * fallback) still apply.
 * @return `null` if MDM set the websocket of this account ([NativePushState.webSocketMdm], "on" or "off": MDM wins) or
 * a user or MDM setting is still unwritten ([NativePushState.webSocketTarget] not of the build default): the account is
 * skipped and that setting stays as it is, so its PushTokenUpdater still writes it at the next start (also in a build
 * without the build default). Replacing it would lose e.g. a user "off" whose status write failed.
 */
internal fun NativePushState.withBuildDefaultWebSocket(): NativePushState? =
    if (webSocketMdm != null || (webSocketTarget != null && !webSocketTargetByBuildDefault)) {
        null
    } else {
        copy(
            webSocketTarget = true,
            webSocketTargetByBuildDefault = true,
            webSocketSettingRevision = webSocketSettingRevision + 1,
        )
    }

/**
 * The app must not turn the persistent websocket on by itself: MDM set it, or the user turned it off (also while that
 * choice is not written yet).
 */
internal val NativePushState.blocksAutomaticWebSocket: Boolean
    get() = webSocketMdm != null || webSocketUserOff || webSocketTarget == false

/** Something the app or an unfinished setting would still do with the websocket of this account. */
internal val NativePushState.hasWebSocketClaim: Boolean
    get() = webSocketAutoEnabled || webSocketFallbackPending || webSocketTarget != null

/**
 * Forgets the target of the setting with [revision] once its status was written. With [alsoForgetAppMarkers] (the
 * alignment forced only at runtime wrote "on") the automatic marker ([NativePushState.webSocketAutoEnabled]) and a
 * pending fallback ([NativePushState.webSocketFallbackPending]) are forgotten in this same write: the "on" belongs to
 * the runtime value now, so a pending cleanup of this account's PushTokenUpdater (which does not know the runtime
 * value) cannot turn it off again; a pending cleanup then only finishes its server flag. Nothing is changed if another
 * setting came in since (revision changed).
 */
internal suspend fun PushTokenRepository.forgetWebSocketTarget(
    revision: Long,
    alsoForgetAppMarkers: Boolean = false,
): Either<StorageFailure, Unit> =
    updateNativePushState { state ->
        val written = state.webSocketTarget != null && state.webSocketSettingRevision == revision
        val forgotten = state.copy(
            webSocketTarget = null,
            webSocketTargetByBuildDefault = false,
            webSocketAutoEnabled = state.webSocketAutoEnabled && !alsoForgetAppMarkers,
            webSocketFallbackPending = state.webSocketFallbackPending && !alsoForgetAppMarkers,
        )
        NativePushStateTransition(if (written) forgotten else null, Unit)
    }

/**
 * Must run inside [PersistentWebSocketStatusLock]. Writes a user or MDM target that was recorded but maybe not written
 * (failed write, process death), then forgets it. A target of the build default
 * ([NativePushState.webSocketTargetByBuildDefault]) is written only while [forcedByBuildDefault] (the fixed build value)
 * is set; otherwise it is dropped without changing the status, also if the app had forced the alignment at runtime
 * (e.g. no Google services). This process does not know the app's current runtime value; the app aligns at every start
 * with it and records a target that still applies again itself.
 * @return `true` if no target is left, so the app may act on the websocket
 */
internal suspend fun finishWebSocketSetting(
    pushTokenRepository: PushTokenRepository,
    sessionRepository: SessionRepository,
    userId: UserId,
    forcedByBuildDefault: Boolean,
): Boolean {
    val state = pushTokenRepository.getNativePushState().getOrElse {
        kaliumLogger.e("Failed to read the native push state for an unfinished websocket setting: $it")
        return false
    }
    val target = state.webSocketTarget ?: return true
    // Only the fixed build value may resume a target of the alignment. Forced at runtime, it is dropped: the app's own
    // alignment runs at every start with the current runtime value and records a target that still applies again
    // itself, while writing it here could turn the websocket on after the app stopped forcing it.
    if (state.webSocketTargetByBuildDefault && !forcedByBuildDefault) {
        kaliumLogger.i("The fixed build default does not force the websocket, dropping the unwritten alignment target")
        return pushTokenRepository.forgetWebSocketTarget(state.webSocketSettingRevision)
            .onFailure { kaliumLogger.e("Failed to drop the unwritten websocket setting of the build default: $it") }
            .isRight()
    }
    sessionRepository.updatePersistentWebSocketStatus(userId, target).onFailure {
        kaliumLogger.e("Failed to write the websocket setting of the user or MDM, retrying later: $it")
        return false
    }
    return pushTokenRepository.forgetWebSocketTarget(state.webSocketSettingRevision)
        .onFailure { kaliumLogger.e("Failed to forget the written websocket setting: $it") }
        .isRight()
}
