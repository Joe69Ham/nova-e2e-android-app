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
        // As before the build default: the bulk write covers every account valid when it runs.
        writeWebSocketSettingForAllAccounts(
            sessionRepository,
            userSessionScopeProvider,
            enabled,
            "MDM",
            bulkWriteOnlyRecordedAccounts = false,
        ) {
            it.withWebSocketSetting(enabled, byMdm = true)
        }.fold({ SetAllPersistentWebSocketEnabledResult.Failure(it) }, { SetAllPersistentWebSocketEnabledResult.Success })
    }
}

/**
 * Must run inside [PersistentWebSocketStatusLock]. Records the setting ([record], which must set
 * [NativePushState.webSocketTarget] and bump [NativePushState.webSocketSettingRevision], or return `null` to skip the
 * account) in the native push state of every valid account, then writes the status [enabled] for the recorded accounts
 * and forgets the targets that were written. With every account recorded this is one bulk write: with
 * [bulkWriteOnlyRecordedAccounts] of exactly the accounts read and recorded here (an account added in between is not
 * written; used by the build default), otherwise of every account valid when it runs (MDM, as before). If an account
 * was not recorded or skipped, each recorded account is written on its own, a skipped one is not written at all.
 *
 * Result: [Either.Right] if every account was either written or skipped. [Either.Left] if the accounts could not be read,
 * an account could not be recorded (storage failure, held by another process; it is not written) or a status write
 * failed. A failure can be partial: other accounts may already be written, and a recorded target whose status write
 * failed stays and is written by the account's PushTokenUpdater at its next start. A target that was written but could
 * not be forgotten is only logged (the result stays a success): it is written again, with the same value, at the next
 * start. Unexpected exceptions are not caught here (as for MDM before); the caller decides. [origin] only names the
 * setting in the logs. With [forgetAppMarkersWhenWritten] a written target is forgotten together with the app's markers
 * (see [forgetWebSocketTarget]); an account whose status write failed keeps them.
 */
internal suspend fun writeWebSocketSettingForAllAccounts(
    sessionRepository: SessionRepository,
    userSessionScopeProvider: UserSessionScopeProvider,
    enabled: Boolean,
    origin: String,
    bulkWriteOnlyRecordedAccounts: Boolean,
    forgetAppMarkersWhenWritten: Boolean = false,
    record: (NativePushState) -> NativePushState?,
): Either<CoreFailure, Unit> {
    val accounts = sessionRepository.allValidSessions().getOrElse {
        kaliumLogger.e("$ALL_ACCOUNTS_TAG Failed to read the accounts, $origin websocket setting not applied: $it")
        return Either.Left(it)
    }
    // Recorded first: if the process dies before the status write, the target is written at the next start.
    val outcomes = accounts.map { it.userId }.associateWith { recordSetting(userSessionScopeProvider, it, origin, forgetAppMarkersWhenWritten, record) }
    val notRecorded = outcomes.count { it.value == RecordOutcome.NotRecorded }
    val skipped = outcomes.count { it.value == RecordOutcome.Skipped }
    if (notRecorded == 0 && skipped == 0) {
        val written = if (bulkWriteOnlyRecordedAccounts) {
            sessionRepository.setPersistentWebSocketEnabled(outcomes.keys.toList(), enabled)
        } else {
            sessionRepository.setAllPersistentWebSocketEnabled(enabled)
        }
        return written.map {
            outcomes.values.forEach { (it as RecordOutcome.Recorded).forget(origin) }
        }
    }
    if (skipped > 0) kaliumLogger.i("$ALL_ACCOUNTS_TAG $skipped account(s) skipped, the $origin websocket setting does not apply")
    var failure: CoreFailure? = if (notRecorded == 0) {
        null
    } else {
        StorageFailure.Generic(IllegalStateException("$notRecorded account(s) could not record the $origin websocket setting"))
    }
    outcomes.forEach { (userId, outcome) ->
        if (outcome !is RecordOutcome.Recorded) return@forEach
        sessionRepository.updatePersistentWebSocketStatus(userId, enabled).fold({ failure = it }, { outcome.forget(origin) })
    }
    return failure?.let { Either.Left(it) } ?: Either.Right(Unit)
}

private sealed interface RecordOutcome {
    class Recorded(
        val repository: PushTokenRepository,
        val revision: Long,
        val forgetAppMarkers: Boolean,
    ) : RecordOutcome {
        suspend fun forget(origin: String) {
            repository.forgetWebSocketTarget(revision, alsoForgetAppMarkers = forgetAppMarkers).onFailure {
                kaliumLogger.e(
                    "$ALL_ACCOUNTS_TAG Failed to forget the written $origin websocket setting, written again on the next start: $it"
                )
            }
        }
    }

    /** [record] returned `null`: the setting does not apply to this account, nothing was changed. */
    data object Skipped : RecordOutcome

    /** Storage failure or held by another process: not recorded, so not written either. */
    data object NotRecorded : RecordOutcome
}

private suspend fun recordSetting(
    userSessionScopeProvider: UserSessionScopeProvider,
    userId: UserId,
    origin: String,
    forgetAppMarkers: Boolean,
    record: (NativePushState) -> NativePushState?,
): RecordOutcome = try {
    val repository = userSessionScopeProvider.open(userId) { pushTokenRepository }
    repository.updateNativePushState<Long?> { state ->
        val recorded = record(state)
        NativePushStateTransition(recorded, recorded?.webSocketSettingRevision)
    }.fold({
        kaliumLogger.e("$ALL_ACCOUNTS_TAG Failed to record the $origin websocket setting for an account, not writing it: $it")
        RecordOutcome.NotRecorded
    }, { revision ->
        if (revision == null) RecordOutcome.Skipped else RecordOutcome.Recorded(repository, revision, forgetAppMarkers)
    })
} catch (_: AccountBusyException) {
    kaliumLogger.w("$ALL_ACCOUNTS_TAG Account held by another process, its websocket setting is not written now")
    RecordOutcome.NotRecorded
}

private const val ALL_ACCOUNTS_TAG = "SetPersistentWebSocketForAllUsers"
