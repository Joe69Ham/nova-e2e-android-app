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
package com.wire.android.services

import androidx.work.ExistingWorkPolicy
import com.wire.android.workmanager.worker.NotificationFetchWorker
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.feature.session.GetAllSessionsResult

/**
 * Decides which notification-fetch jobs an FCM data payload schedules.
 *
 * Valid sessions are loaded through [allSessions], which must be
 * `coreLogic.getGlobalScope().session.allSessions()` ([com.wire.kalium.logic.feature.session.GetSessionsUseCase]).
 * That use case reads only valid sessions (`SessionRepository.allValidSessions()`).
 */
internal class FcmNotificationFetchPlanner(
    private val allSessions: suspend () -> GetAllSessionsResult,
) {
    fun isContentlessWakeSignal(data: Map<String, String>): Boolean =
        data[KEY_VERSION] == WAKE_VERSION && data[KEY_USER].isNullOrEmpty()

    /** Old payload: `data["user"]` is passed through unchanged. Missing user becomes an empty id, as before. */
    fun planLegacyUser(data: Map<String, String>): PlannedNotificationFetch =
        planned(data[KEY_USER].orEmpty())

    suspend fun planWakeSignal(): WakeSignalPlan = when (val result = allSessions()) {
        is GetAllSessionsResult.Success -> WakeSignalPlan.Ready(
            result.sessions
                .filterIsInstance<AccountInfo.Valid>()
                .map { it.userId.value }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { planned(it) }
        )
        is GetAllSessionsResult.Failure -> WakeSignalPlan.SessionsUnavailable
    }

    private fun planned(userId: String) = PlannedNotificationFetch(
        uniqueWorkName = NotificationFetchWorker.WORK_NAME_PREFIX_PER_USER + userId,
        userId = userId,
        existingWorkPolicy = ExistingWorkPolicy.KEEP,
    )

    private companion object {
        const val KEY_USER = "user"
        const val KEY_VERSION = "v"
        const val WAKE_VERSION = "1"
    }
}

internal data class PlannedNotificationFetch(
    val uniqueWorkName: String,
    val userId: String,
    val existingWorkPolicy: ExistingWorkPolicy,
)

internal sealed interface WakeSignalPlan {
    data class Ready(val works: List<PlannedNotificationFetch>) : WakeSignalPlan
    data object SessionsUnavailable : WakeSignalPlan
}
