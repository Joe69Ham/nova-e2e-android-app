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
 * Valid sessions come from [allSessions], which the fan-out worker must set to
 * `coreLogic.getGlobalScope().session.allSessions()`
 * ([com.wire.kalium.logic.feature.session.GetSessionsUseCase]). That use case reads only valid
 * sessions (`SessionRepository.allValidSessions()`). The FCM callback itself does not call it.
 */
internal class FcmNotificationFetchPlanner(
    private val allSessions: suspend () -> GetAllSessionsResult = {
        error("sessions are read by FcmWakeFanoutWorker, not on the FCM thread")
    }
) {
    fun isContentlessWakeSignal(data: Map<String, String>): Boolean =
        data[KEY_VERSION] == WAKE_VERSION && data[KEY_USER].isNullOrEmpty()

    /** Old payload: `data["user"]` is passed through unchanged. Missing user becomes an empty id, as before. */
    fun planLegacyUser(data: Map<String, String>): PlannedNotificationFetch =
        planned(data[KEY_USER].orEmpty())

    /**
     * One unique fan-out job. The FCM callback only enqueues this and returns.
     *
     * [ExistingWorkPolicy.REPLACE] because the fan-out is idempotent: it reads the valid
     * sessions at run time and enqueues `message-sync-<userId>`. A second wake replaces
     * an unfinished fan-out instead of waiting behind it.
     *
     * [ExistingWorkPolicy.APPEND_OR_REPLACE] does not do that on work-runtime 2.12.0.
     * An unfinished leaf (RUNNING or backoff) becomes a prerequisite, so the new run
     * stays BLOCKED until that leaf SUCCEEDED. The policy replaces the chain only when
     * the previous work is FAILED or CANCELLED. [androidx.work.ListenableWorker.Result.retry]
     * never reaches those states. From API 31 a retry after attempt 0 is also no longer
     * expedited, so a database error would hold back every later wake.
     * [ExistingWorkPolicy.KEEP] would drop the second wake.
     */
    fun planWakeFanout(): PlannedWakeFanout = PlannedWakeFanout(
        uniqueWorkName = FANOUT_WORK_NAME,
        existingWorkPolicy = ExistingWorkPolicy.REPLACE
    )

    suspend fun planWakeSignal(): WakeSignalPlan = when (val result = allSessions()) {
        is GetAllSessionsResult.Success -> WakeSignalPlan.Ready(
            result.sessions
                .filterIsInstance<AccountInfo.Valid>()
                .map { it.userId.value }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { planned(it) }
        )
        GetAllSessionsResult.Failure.NoSessionFound -> WakeSignalPlan.NoSessionFound
        is GetAllSessionsResult.Failure.Generic -> WakeSignalPlan.Retry
    }

    /**
     * KEEP stays for the legacy payload and for the per-user job the fan-out enqueues.
     *
     * A second `message-sync-<userId>` is dropped while that unique work is unfinished.
     * [com.wire.android.util.lifecycle.SyncLifecycleManager.syncTemporarily] releases the
     * sync request when its `syncExecutor.request` block ends, after
     * `delay(stayAliveExtraDuration)` (see `SyncLifecycleManager`, the request block).
     * That is earlier than WorkManager marking the worker finished. The gap is
     * milliseconds, not "the observers are still joined to the same run".
     * KEEP still stays: the legacy payload uses the same unique name, so another
     * policy would change that path too.
     */
    private fun planned(userId: String) = PlannedNotificationFetch(
        uniqueWorkName = NotificationFetchWorker.WORK_NAME_PREFIX_PER_USER + userId,
        userId = userId,
        existingWorkPolicy = ExistingWorkPolicy.KEEP,
    )

    internal companion object {
        const val FANOUT_WORK_NAME = "fcm-wake-fanout"
        private const val KEY_USER = "user"
        private const val KEY_VERSION = "v"
        private const val WAKE_VERSION = "1"
    }
}

internal data class PlannedWakeFanout(
    val uniqueWorkName: String,
    val existingWorkPolicy: ExistingWorkPolicy
)

internal data class PlannedNotificationFetch(
    val uniqueWorkName: String,
    val userId: String,
    val existingWorkPolicy: ExistingWorkPolicy
)

internal sealed interface WakeSignalPlan {
    data class Ready(val works: List<PlannedNotificationFetch>) : WakeSignalPlan
    data object NoSessionFound : WakeSignalPlan
    data object Retry : WakeSignalPlan
}
