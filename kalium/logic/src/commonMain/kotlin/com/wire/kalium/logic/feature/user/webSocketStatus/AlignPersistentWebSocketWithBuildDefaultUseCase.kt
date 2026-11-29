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

import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * For builds whose default forces the persistent websocket on (the switch is fixed "on",
 * KaliumConfigs.persistentWebSocketForcedByBuildDefault): turns it on for every valid account MDM did not set. Unlike
 * [SetPersistentWebSocketForAllUsersUseCase] (MDM) it does not record an MDM setting. It clears a user "off" (which the
 * fixed switch cannot offer) and keeps the markers of the native push fallback (ignored under the build default).
 * Without the build default it does nothing.
 */
public interface AlignPersistentWebSocketWithBuildDefaultUseCase {
    public suspend operator fun invoke(): AlignPersistentWebSocketWithBuildDefaultResult
}

/**
 * - [Success]: every valid account is on now, or was skipped because MDM set its websocket ("on" or "off": MDM wins).
 *   A written target that could not be forgotten is written again (same value) at the account's next start.
 * - [NotForced]: the build default does not force the websocket; nothing was read or changed.
 * - [Failure]: not every account could be turned on. This can be a partial result: other accounts may already be on.
 *   An account that could not be recorded (storage failure, held by another process) is unchanged; one whose status
 *   write failed keeps "on" as its target and is turned on by its PushTokenUpdater at its next start. Calling again later
 *   is safe (idempotent).
 */
public sealed class AlignPersistentWebSocketWithBuildDefaultResult {
    public data object Success : AlignPersistentWebSocketWithBuildDefaultResult()
    public data object NotForced : AlignPersistentWebSocketWithBuildDefaultResult()
    public data class Failure(val failure: CoreFailure) : AlignPersistentWebSocketWithBuildDefaultResult()
}

/**
 * Same lock and order as MDM and the user: every account records "on" as its target before the status is written; a
 * target that was not written is written by the account's PushTokenUpdater at its next start. An account MDM set is
 * skipped inside the same locked state update, so MDM cannot be overtaken in between.
 */
internal class AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(
    private val sessionRepository: SessionRepository,
    private val userSessionScopeProvider: UserSessionScopeProvider,
    private val forcedByBuildDefault: Boolean,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) : AlignPersistentWebSocketWithBuildDefaultUseCase {
    override suspend operator fun invoke(): AlignPersistentWebSocketWithBuildDefaultResult {
        if (!forcedByBuildDefault) {
            kaliumLogger.i("$TAG The build default does not force the persistent websocket, nothing to align")
            return AlignPersistentWebSocketWithBuildDefaultResult.NotForced
        }
        return webSocketLock.withLock {
            writeWebSocketSettingForAllAccounts(
                sessionRepository,
                userSessionScopeProvider,
                enabled = true,
                origin = "build default",
            ) { it.withBuildDefaultWebSocket() }
        }.fold(
            { AlignPersistentWebSocketWithBuildDefaultResult.Failure(it) },
            { AlignPersistentWebSocketWithBuildDefaultResult.Success }
        )
    }

    private companion object {
        const val TAG = "AlignPersistentWebSocketWithBuildDefault"
    }
}
