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
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.workDataOf
import com.wire.android.BuildConfig
import com.wire.android.appLogger
import com.wire.android.services.PlannedNotificationFetch
import com.wire.android.services.PlannedWakeFanout
import java.util.concurrent.TimeUnit

internal fun enqueuePlannedNotificationFetch(context: Context, plan: PlannedNotificationFetch) {
    val requestBuilder = OneTimeWorkRequestBuilder<NotificationFetchWorker>()
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setInputData(workDataOf(NotificationFetchWorker.USER_ID_INPUT_DATA to plan.userId))

    if (BuildConfig.BACKGROUND_NOTIFICATION_RETRY_ENABLED) {
        requestBuilder.setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        )
        appLogger.d("$TAG: Enqueued NotificationFetchWorker with network constraints")
    } else {
        appLogger.d("$TAG: Enqueued NotificationFetchWorker without network constraints")
    }

    WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
        plan.uniqueWorkName,
        plan.existingWorkPolicy,
        requestBuilder.build()
    )
}

/**
 * [androidx.work.ListenableWorker.Result.retry] uses this request's backoff.
 * A database error while reading sessions waits at least [WorkRequest.MIN_BACKOFF_MILLIS]
 * and then grows exponentially, until [wakeFanoutRetryResult] returns failure.
 * [androidx.work.ExistingWorkPolicy.REPLACE] on this unique name drops an unfinished
 * fan-out so the next wake is not blocked behind it.
 */
internal fun enqueueWakeFanout(context: Context, plan: PlannedWakeFanout) {
    val request = OneTimeWorkRequestBuilder<FcmWakeFanoutWorker>()
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setBackoffCriteria(
            BackoffPolicy.EXPONENTIAL,
            WorkRequest.MIN_BACKOFF_MILLIS,
            TimeUnit.MILLISECONDS
        )
        .build()
    WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
        plan.uniqueWorkName,
        plan.existingWorkPolicy,
        request
    )
}

private const val TAG = "WireFirebaseMessagingService"
