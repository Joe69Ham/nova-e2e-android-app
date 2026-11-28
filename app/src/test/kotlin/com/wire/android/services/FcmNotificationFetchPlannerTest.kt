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
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.logout.LogoutReason
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.session.GetAllSessionsResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FcmNotificationFetchPlannerTest {

    @Test
    fun `given legacy user payload when planning then schedules one kept sync job for that user only`() = runTest {
        var sessionReads = 0
        val planner = planner {
            sessionReads++
            GetAllSessionsResult.Failure.NoSessionFound
        }
        val data = mapOf("user" to USER_A, "v" to "1", "type" to "message")

        assertFalse(planner.isContentlessWakeSignal(data))
        val plan = planner.planLegacyUser(data)

        assertEquals(0, sessionReads)
        assertEquals(keptWork(USER_A), plan)
    }

    @Test
    fun `given payload without user and without wake version when planning then keeps the empty legacy job`() = runTest {
        var sessionReads = 0
        val planner = planner {
            sessionReads++
            GetAllSessionsResult.Failure.NoSessionFound
        }

        assertFalse(planner.isContentlessWakeSignal(emptyMap()))
        assertFalse(planner.isContentlessWakeSignal(mapOf("v" to "2")))
        assertEquals(keptWork(""), planner.planLegacyUser(emptyMap()))
        assertEquals(keptWork(""), planner.planLegacyUser(mapOf("v" to "2")))
        assertEquals(0, sessionReads)
    }

    @Test
    fun `given contentless wake signal when planning then schedules one kept sync job per valid session`() = runTest {
        val planner = planner {
            GetAllSessionsResult.Success(
                listOf(
                    AccountInfo.Valid(UserId(USER_A, "wire.com")),
                    AccountInfo.Invalid(UserId(USER_LOGGED_OUT, "wire.com"), LogoutReason.SELF_SOFT_LOGOUT),
                    AccountInfo.Valid(UserId(USER_A, "wire.com")),
                    AccountInfo.Valid(UserId(USER_B, "wire.com")),
                )
            )
        }
        val data = mapOf("v" to "1")

        assertTrue(planner.isContentlessWakeSignal(data))
        assertTrue(planner.isContentlessWakeSignal(mapOf("v" to "1", "user" to "")))

        assertEquals(
            WakeSignalPlan.Ready(
                listOf(
                    keptWork(USER_A),
                    keptWork(USER_B),
                )
            ),
            planner.planWakeSignal()
        )
    }

    @Test
    fun `given contentless wake signal when scheduling then enqueues one fan-out without reading sessions`() = runTest {
        var sessionReads = 0
        val planner = planner {
            sessionReads++
            GetAllSessionsResult.Failure.NoSessionFound
        }

        val fanout = planner.planWakeFanout()

        assertEquals(0, sessionReads)
        assertEquals(FcmNotificationFetchPlanner.FANOUT_WORK_NAME, fanout.uniqueWorkName)
        assertEquals("fcm-wake-fanout", fanout.uniqueWorkName)
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, fanout.existingWorkPolicy)
    }

    @Test
    fun `given contentless wake signal and no session when planning then there is nothing to do`() = runTest {
        val planner = planner { GetAllSessionsResult.Failure.NoSessionFound }

        assertEquals(WakeSignalPlan.NoSessionFound, planner.planWakeSignal())
    }

    private fun planner(allSessions: suspend () -> GetAllSessionsResult) = FcmNotificationFetchPlanner(allSessions)

    private companion object {
        const val USER_A = "user-a"
        const val USER_B = "user-b"
        const val USER_LOGGED_OUT = "user-logged-out"

        fun keptWork(userId: String) = PlannedNotificationFetch(
            uniqueWorkName = "message-sync-$userId",
            userId = userId,
            existingWorkPolicy = ExistingWorkPolicy.KEEP,
        )
    }
}
