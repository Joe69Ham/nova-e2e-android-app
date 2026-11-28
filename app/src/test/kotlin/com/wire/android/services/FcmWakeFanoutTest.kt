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

import androidx.work.ListenableWorker
import com.wire.android.workmanager.worker.executeWakeFanout
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.logout.LogoutReason
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.session.GetAllSessionsResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FcmWakeFanoutTest {

    @Test
    fun `given valid sessions when the fan-out runs then it enqueues one job per session and succeeds`() = runTest {
        val enqueued = mutableListOf<PlannedNotificationFetch>()

        val result = executeWakeFanout(
            blocked = false,
            readSessions = {
                GetAllSessionsResult.Success(
                    listOf(
                        AccountInfo.Valid(UserId(USER_A, "wire.com")),
                        AccountInfo.Invalid(UserId(USER_LOGGED_OUT, "wire.com"), LogoutReason.SELF_SOFT_LOGOUT),
                        AccountInfo.Valid(UserId(USER_A, "wire.com")),
                        AccountInfo.Valid(UserId("", "wire.com")),
                        AccountInfo.Valid(UserId(USER_B, "wire.com"))
                    )
                )
            },
            enqueue = { enqueued += it }
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(listOf(USER_A, USER_B), enqueued.map { it.userId })
        assertEquals(listOf("message-sync-$USER_A", "message-sync-$USER_B"), enqueued.map { it.uniqueWorkName })
    }

    @Test
    fun `given no session when the fan-out runs then it succeeds without a job`() = runTest {
        var enqueued = 0

        val result = executeWakeFanout(
            blocked = false,
            readSessions = { GetAllSessionsResult.Failure.NoSessionFound },
            enqueue = { enqueued++ }
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(0, enqueued)
    }

    @Test
    fun `given a database failure when the fan-out runs then it retries without a job`() = runTest {
        var enqueued = 0

        val result = executeWakeFanout(
            blocked = false,
            readSessions = {
                GetAllSessionsResult.Failure.Generic(StorageFailure.Generic(IllegalStateException("db")))
            },
            enqueue = { enqueued++ }
        )

        assertEquals(ListenableWorker.Result.retry(), result)
        assertEquals(0, enqueued)
    }

    @Test
    fun `given a blocked device when the fan-out runs then it does not read sessions`() = runTest {
        var reads = 0

        val result = executeWakeFanout(
            blocked = true,
            readSessions = {
                reads++
                GetAllSessionsResult.Failure.NoSessionFound
            },
            enqueue = { error("must not enqueue") }
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(0, reads)
    }

    private companion object {
        const val USER_A = "user-a"
        const val USER_B = "user-b"
        const val USER_LOGGED_OUT = "user-logged-out"
    }
}
