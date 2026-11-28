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
package com.wire.android.workmanager.worker

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.notification.NotificationChannelsManager
import com.wire.android.notification.NotificationConstants
import com.wire.android.notification.NotificationIds
import com.wire.android.services.FcmNotificationFetchPlanner
import com.wire.android.services.PlannedNotificationFetch
import com.wire.android.services.WakeSignalPlan
import com.wire.android.ui.nova.NovaDeviceSupport
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.feature.session.GetAllSessionsResult
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject

/**
 * Reads valid sessions off the FCM thread and enqueues one [NotificationFetchWorker]
 * per session (`message-sync-<userId>`), the same job the legacy payload enqueues directly.
 */
class FcmWakeFanoutWorker
@AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    @KaliumCoreLogic private val coreLogic: CoreLogic,
    private val notificationChannelsManager: NotificationChannelsManager
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): ListenableWorker.Result = executeWakeFanout(
        blocked = NovaDeviceSupport.isBlocked,
        readSessions = { coreLogic.getGlobalScope().session.allSessions() },
        enqueue = { plan -> enqueuePlannedNotificationFetch(applicationContext, plan) },
        runAttemptCount = this.runAttemptCount
    )

    override suspend fun getForegroundInfo(): ForegroundInfo {
        notificationChannelsManager.createRegularChannel(
            NotificationConstants.MESSAGE_SYNC_CHANNEL_ID,
            NotificationConstants.MESSAGE_SYNC_CHANNEL_NAME
        )
        val notification = NotificationCompat.Builder(applicationContext, NotificationConstants.MESSAGE_SYNC_CHANNEL_ID)
            .setSmallIcon(com.wire.android.feature.notification.R.drawable.notification_icon_small)
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setProgress(0, 0, true)
            .setContentTitle(applicationContext.getString(R.string.label_fetching_your_messages))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        return ForegroundInfo(NotificationIds.MESSAGE_SYNC_NOTIFICATION_ID.ordinal, notification)
    }
}

/**
 * [ListenableWorker.getRunAttemptCount] is 0 on the first run.
 * Attempts below this value may [ListenableWorker.Result.retry]. This value and above fail.
 */
internal const val MAX_WAKE_FANOUT_RUN_ATTEMPT = 5

/**
 * Maps [ListenableWorker.getRunAttemptCount] to retry or failure.
 * The first run reports 0. [MAX_WAKE_FANOUT_RUN_ATTEMPT] and above fail.
 */
internal fun wakeFanoutRetryResult(runAttemptCount: Int): ListenableWorker.Result =
    if (runAttemptCount >= MAX_WAKE_FANOUT_RUN_ATTEMPT) {
        ListenableWorker.Result.failure()
    } else {
        ListenableWorker.Result.retry()
    }

internal suspend fun executeWakeFanout(
    blocked: Boolean,
    readSessions: suspend () -> GetAllSessionsResult,
    enqueue: (PlannedNotificationFetch) -> Unit,
    runAttemptCount: Int = 0,
): ListenableWorker.Result {
    if (blocked) return ListenableWorker.Result.success()
    return when (val plan = FcmNotificationFetchPlanner(readSessions).planWakeSignal()) {
        is WakeSignalPlan.Ready -> {
            appLogger.i("$TAG: scheduling sync for ${plan.works.size} sessions")
            plan.works.forEach(enqueue)
            ListenableWorker.Result.success()
        }
        WakeSignalPlan.NoSessionFound -> {
            appLogger.i("$TAG: no session")
            ListenableWorker.Result.success()
        }
        WakeSignalPlan.Retry -> {
            val result = wakeFanoutRetryResult(runAttemptCount)
            if (runAttemptCount >= MAX_WAKE_FANOUT_RUN_ATTEMPT) {
                appLogger.w("$TAG: sessions unavailable, giving up")
            } else {
                appLogger.w("$TAG: sessions unavailable, retrying")
            }
            result
        }
    }
}

private const val TAG = "FcmWakeFanout"
