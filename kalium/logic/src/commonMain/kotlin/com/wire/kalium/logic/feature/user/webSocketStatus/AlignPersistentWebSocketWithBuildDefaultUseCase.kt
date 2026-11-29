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
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * For builds whose default forces the persistent websocket on (the switch is fixed "on"): turns it on for every valid
 * account. Unlike [SetPersistentWebSocketForAllUsersUseCase] (MDM) it does not record an MDM setting; it forgets the
 * websocket the app turned on by itself after `app-not-found` and a user "off" (which the fixed switch cannot offer).
 */
public interface AlignPersistentWebSocketWithBuildDefaultUseCase {
    public suspend operator fun invoke(): AlignPersistentWebSocketWithBuildDefaultResult
}

public sealed class AlignPersistentWebSocketWithBuildDefaultResult {
    public data object Success : AlignPersistentWebSocketWithBuildDefaultResult()
    public data class Failure(val failure: CoreFailure) : AlignPersistentWebSocketWithBuildDefaultResult()
}

/**
 * Same lock and order as MDM and the user: every account records "on" as its target (and drops the app's own markers)
 * before the status is written; a target that was not written is written by the account's PushTokenUpdater at its next
 * start. An account whose setting cannot be recorded (storage failure, held by another process) is not written, the
 * result is then a failure and the caller may try again later.
 */
internal class AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(
    private val sessionRepository: SessionRepository,
    private val userSessionScopeProvider: UserSessionScopeProvider,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) : AlignPersistentWebSocketWithBuildDefaultUseCase {
    @Suppress("TooGenericExceptionCaught")
    override suspend operator fun invoke(): AlignPersistentWebSocketWithBuildDefaultResult = try {
        webSocketLock.withLock {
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
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        kaliumLogger.e("$TAG Failed to align the persistent websocket with the build default: ${e::class.simpleName}")
        AlignPersistentWebSocketWithBuildDefaultResult.Failure(StorageFailure.Generic(e))
    }

    private companion object {
        const val TAG = "AlignPersistentWebSocketWithBuildDefault"
    }
}
