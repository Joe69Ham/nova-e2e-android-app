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
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * For builds whose default forces the persistent websocket on (the switch is fixed "on",
 * KaliumConfigs.persistentWebSocketForcedByBuildDefault): turns it on for every valid account MDM did not set. Unlike
 * [SetPersistentWebSocketForAllUsersUseCase] (MDM) it records neither an MDM setting nor a user choice: a user "off"
 * and the markers of the native push fallback stay stored (ignored under the build default), so a later build without
 * the build default respects them again and never turns the websocket on for a user who turned it off. Forced only at
 * runtime (the fixed build value not set), the automatic marker and a pending fallback of an aligned account are
 * forgotten instead once its "on" was written, so a pending cleanup cannot turn the aligned websocket off again; an
 * account whose status write failed keeps them. Its unwritten
 * target is marked as the build default's and written at the next start only while the fixed build value is set;
 * otherwise it is dropped, also if the app forced the alignment at runtime (the app aligns again at every start with its
 * current runtime value and records a target that still applies again). Not forced, it does nothing.
 */
public interface AlignPersistentWebSocketWithBuildDefaultUseCase {
    /**
     * @param forced the app's runtime value whether the websocket is on by default (e.g. the build value or no Google
     * services on the device). Only this decides whether the accounts are aligned, also if the fixed build value
     * (KaliumConfigs.persistentWebSocketForcedByBuildDefault) is not set; `false` returns
     * [AlignPersistentWebSocketWithBuildDefaultResult.NotForced].
     */
    public suspend operator fun invoke(forced: Boolean): AlignPersistentWebSocketWithBuildDefaultResult
}

/**
 * - [Success]: every account captured by this alignment (the valid accounts read at its start; one added later is not
 *   touched) is on now, or was skipped: MDM set its websocket ("on" or "off": MDM wins), or a user or MDM setting of it
 *   is still unwritten (kept, its PushTokenUpdater writes it at the account's next start), or it was logged out
 *   meanwhile (the bulk status write only covers accounts that are still valid, `logout_reason IS NULL`). A written
 *   target that could not be forgotten is written again (same value) at the account's next start only while the
 *   fixed build default forces the websocket; otherwise it is dropped there without a status write, and the app's
 *   alignment at its next start writes it again itself.
 * - [NotForced]: called with `forced = false`; nothing was read or changed.
 * - [Failure]: not every account could be turned on. This can be a partial result: other accounts may already be on.
 *   An account that could not be recorded (storage failure, held by another process) is unchanged; one whose status
 *   write failed keeps "on" as its target and is turned on by its PushTokenUpdater at its next start only if the fixed
 *   build default forces the websocket then. Otherwise the target is NOT resumed there but dropped without a status
 *   write (the app's markers, e.g. a pending fallback, are kept), and the app's alignment repeats it itself at its next
 *   start if its runtime value still forces the websocket. An unexpected exception is returned as a failure too.
 *   Calling again later is safe (idempotent).
 */
public sealed class AlignPersistentWebSocketWithBuildDefaultResult {
    public data object Success : AlignPersistentWebSocketWithBuildDefaultResult()
    public data object NotForced : AlignPersistentWebSocketWithBuildDefaultResult()
    public data class Failure(val failure: CoreFailure) : AlignPersistentWebSocketWithBuildDefaultResult()
}

/**
 * Same lock and order as MDM and the user: every account records "on" as its target before the status is written; a
 * target that was not written is written by the account's PushTokenUpdater at its next start. An account MDM set is
 * skipped inside the same locked state update, so MDM cannot be overtaken in between; so is an account with an unwritten
 * user or MDM setting, which is never replaced.
 */
internal class AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(
    private val sessionRepository: SessionRepository,
    private val userSessionScopeProvider: UserSessionScopeProvider,
    private val forcedByBuildDefault: Boolean,
    private val webSocketLock: Mutex = PersistentWebSocketStatusLock.mutex,
) : AlignPersistentWebSocketWithBuildDefaultUseCase {
    override suspend operator fun invoke(forced: Boolean): AlignPersistentWebSocketWithBuildDefaultResult {
        if (!forced) {
            kaliumLogger.i("$TAG The persistent websocket is not forced by default, nothing to align")
            return AlignPersistentWebSocketWithBuildDefaultResult.NotForced
        }
        // Forced only at runtime: the app's markers of an aligned account are forgotten once its "on" is written.
        return alignAllAccounts(forcedAtRuntime = !forcedByBuildDefault).fold(
            { AlignPersistentWebSocketWithBuildDefaultResult.Failure(it) },
            { AlignPersistentWebSocketWithBuildDefaultResult.Success }
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun alignAllAccounts(forcedAtRuntime: Boolean): Either<CoreFailure, Unit> = try {
        webSocketLock.withLock {
            writeWebSocketSettingForAllAccounts(
                sessionRepository,
                userSessionScopeProvider,
                enabled = true,
                origin = "build default",
                bulkWriteOnlyRecordedAccounts = true,
                forgetAppMarkersWhenWritten = forcedAtRuntime,
            ) { it.withBuildDefaultWebSocket() }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        kaliumLogger.e("$TAG Failed to align the persistent websocket: ${e::class.simpleName}")
        Either.Left(StorageFailure.Generic(e))
    }

    private companion object {
        const val TAG = "AlignPersistentWebSocketWithBuildDefault"
    }
}
