/*
 * Wire
 * Copyright (C) 2025 Wire Swiss GmbH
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
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.map
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.AccountBusyException
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * This use case is responsible for setting the persistent web socket connection status for all users.
 */
public interface SetPersistentWebSocketForAllUsersUseCase {
    /**
     * @param enabled true if the persistent web socket connection should be enabled for all users, false otherwise
     */
    public suspend operator fun invoke(enabled: Boolean): SetAllPersistentWebSocketEnabledResult
}

public sealed class SetAllPersistentWebSocketEnabledResult {
    public data object Success : SetAllPersistentWebSocketEnabledResult()
    public data class Failure(val failure: CoreFailure) : SetAllPersistentWebSocketEnabledResult()
}

/**
 * Used by MDM. Every account records the MDM value in its native push state, in the same locked step that forgets
 * that the app turned the websocket on, before the status is written: PushTokenUpdater must never change a websocket
 * MDM set (neither turn it off after native push recovered nor on after `app-not-found`). If the status write fails
 * or the process dies before it, each account's PushTokenUpdater writes the recorded value at its next start.
 * An account whose value cannot be recorded (storage failure, held by another process) is not written, so an MDM
 * setting is never marked as automatic; the result is then a failure. The app applies MDM only when enforcement is
 * turned on, so such an account keeps its previous status until MDM is applied again.
 */
internal class SetPersistentWebSocketForAllUsersUseCaseImpl(
    private val sessionRepository: SessionRepository,
    private val userSessionScopeProvider: UserSessionScopeProvider,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) : SetPersistentWebSocketForAllUsersUseCase {
    override suspend operator fun invoke(enabled: Boolean): SetAllPersistentWebSocketEnabledResult = webSocketLock.withLock {
        writeWebSocketSettingForAllAccounts(sessionRepository, userSessionScopeProvider, enabled, "MDM") {
            it.withWebSocketSetting(enabled, byMdm = true)
        }.fold({ SetAllPersistentWebSocketEnabledResult.Failure(it) }, { SetAllPersistentWebSocketEnabledResult.Success })
    }
}

/**
 * Must run inside [PersistentWebSocketStatusLock]. Records the setting ([record], which must set
 * [NativePushState.webSocketTarget] and bump [NativePushState.webSocketSettingRevision]) in the native push state of every
 * valid account, then writes the status [enabled] and forgets the targets that were written. An account whose setting
 * cannot be recorded (storage failure, held by another process) is not written; the result is then a failure.
 * [origin] only names the setting in the logs.
 */
internal suspend fun writeWebSocketSettingForAllAccounts(
    sessionRepository: SessionRepository,
    userSessionScopeProvider: UserSessionScopeProvider,
    enabled: Boolean,
    origin: String,
    record: (NativePushState) -> NativePushState,
): Either<CoreFailure, Unit> {
    val accounts = sessionRepository.allValidSessions().getOrElse {
        kaliumLogger.e("$ALL_ACCOUNTS_TAG Failed to read the accounts, $origin websocket setting not applied: $it")
        return Either.Left(it)
    }
    // Recorded first: if the process dies before the status write, the target is written at the next start.
    val recorded = accounts.map { it.userId }.associateWith { recordSetting(userSessionScopeProvider, it, origin, record) }
    val notRecorded = recorded.count { it.value == null }
    return if (notRecorded == 0) {
        sessionRepository.setAllPersistentWebSocketEnabled(enabled).map {
            recorded.values.forEach { it?.forget(origin) }
        }
    } else {
        var failure: CoreFailure = StorageFailure.Generic(
            IllegalStateException("$notRecorded account(s) could not record the $origin websocket setting")
        )
        recorded.forEach { (userId, record) ->
            if (record == null) return@forEach
            sessionRepository.updatePersistentWebSocketStatus(userId, enabled).fold({ failure = it }, { record.forget(origin) })
        }
        Either.Left(failure)
    }
}

private class RecordedSetting(val repository: PushTokenRepository, val revision: Long) {
    suspend fun forget(origin: String) {
        repository.forgetWebSocketTarget(revision).onFailure {
            kaliumLogger.e("$ALL_ACCOUNTS_TAG Failed to forget the written $origin websocket setting, written again on the next start: $it")
        }
    }
}

private suspend fun recordSetting(
    userSessionScopeProvider: UserSessionScopeProvider,
    userId: UserId,
    origin: String,
    record: (NativePushState) -> NativePushState,
): RecordedSetting? = try {
    val repository = userSessionScopeProvider.open(userId) { pushTokenRepository }
    repository.updateNativePushState { state ->
        val recorded = record(state)
        NativePushStateTransition(recorded, recorded.webSocketSettingRevision)
    }.map { RecordedSetting(repository, it) }.getOrElse {
        kaliumLogger.e("$ALL_ACCOUNTS_TAG Failed to record the $origin websocket setting for an account, not writing it: $it")
        null
    }
} catch (_: AccountBusyException) {
    kaliumLogger.w("$ALL_ACCOUNTS_TAG Account held by another process, its websocket setting is not written now")
    null
}

private const val ALL_ACCOUNTS_TAG = "SetPersistentWebSocketForAllUsers"
