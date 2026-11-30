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

package com.wire.android.feature

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.auth.PersistentWebSocketStatus
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.user.webSocketStatus.SetAllPersistentWebSocketEnabledResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AlignPersistentWebSocketWithDefaultUseCaseTest {

    private val userA = UserId("a", "e2e.novaos.cloud")
    private val userB = UserId("b", "e2e.novaos.cloud")
    private val userGone = UserId("gone", "e2e.novaos.cloud")
    private val coreLogic: CoreLogic = mockk(relaxed = true)
    private val setAllUseCase get() = coreLogic.getGlobalScope().setAllPersistentWebSocketEnabled

    @Test
    fun `given always-on build, when a valid account stored off, then turn the stored value on and never off`() = runTest {
        val stub = setAllUseCase
        coEvery { stub(true) } returns SetAllPersistentWebSocketEnabledResult.Success
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(
            listOf(userA, userB),
            listOf(PersistentWebSocketStatus(userA, false), PersistentWebSocketStatus(userB, true))
        )

        val setAll = setAllUseCase
        coVerify(exactly = 1) { setAll(true) }
        coVerify(exactly = 0) { setAll(false) }
    }

    @Test
    fun `given always-on build, when all valid accounts are already on, then write nothing`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, true)))

        val setAll = setAllUseCase
        coVerify(exactly = 0) { setAll(any()) }
    }

    @Test
    fun `given build where the connection is optional, when an account stored off, then write nothing`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { false }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        val setAll = setAllUseCase
        coVerify(exactly = 0) { setAll(any()) }
    }

    @Test
    fun `given always-on build, when only an account that is no longer valid stored off, then write nothing`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userGone, false)))

        val setAll = setAllUseCase
        coVerify(exactly = 0) { setAll(any()) }
    }

    @Test
    fun `given always-on build, when there are no valid accounts, then write nothing`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(emptyList(), listOf(PersistentWebSocketStatus(userA, false)))

        val setAll = setAllUseCase
        coVerify(exactly = 0) { setAll(any()) }
    }

    @Test
    fun `given always-on build, when writing fails, then the error is caught`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } throws IllegalStateException("db")

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, maxAttempts = 4) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        // bounded here; in the app it keeps retrying every 10 minutes while nothing changes
        coVerify(exactly = 4) { setAll(true) }
    }

    @Test
    fun `given always-on build, when the storage reports a failure, then it is only logged`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Failure(StorageFailure.DataNotFound)

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, maxAttempts = 4) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 4) { setAll(true) }
    }

    @Test
    fun `given always-on build, when the first attempt fails and a retry succeeds, then stop retrying`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returnsMany listOf(
            SetAllPersistentWebSocketEnabledResult.Failure(StorageFailure.DataNotFound),
            SetAllPersistentWebSocketEnabledResult.Success,
        )

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 2) { setAll(true) }
    }

    @Test
    fun `given always-on build, when the first attempt succeeds, then do not retry`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Success

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { setAll(true) }
    }

    @Test
    fun `given always-on build, when aligning succeeds, then schedule the connection check once`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Success
        var scheduled = 0

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, onAligned = { scheduled++ }) { true }(
            listOf(userA),
            listOf(PersistentWebSocketStatus(userA, false))
        )

        assertEquals(1, scheduled)
    }

    @Test
    fun `given always-on build, when every attempt fails, then do not schedule the connection check`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Failure(StorageFailure.DataNotFound)
        var scheduled = 0

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, maxAttempts = 4, onAligned = { scheduled++ }) { true }(
            listOf(userA),
            listOf(PersistentWebSocketStatus(userA, false))
        )

        assertEquals(0, scheduled)
    }

    @Test
    fun `given always-on build, when scheduling the check throws, then the alignment is retried until it is scheduled`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Success
        var calls = 0

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, onAligned = { if (++calls < 3) error("no work manager") }) { true }(
            listOf(userA),
            listOf(PersistentWebSocketStatus(userA, false))
        )

        assertEquals(3, calls)
        coVerify(exactly = 3) { setAll(true) }
    }

    @Test
    fun `given always-on build, when the own write cancels the caller (collectLatest), then the check is still scheduled once`() =
        runTest {
            val setAll = setAllUseCase
            var scheduled = 0
            lateinit var job: Job
            // the status written by setAll is observed by the caller; its emission cancels the running alignment
            coEvery { setAll(true) } coAnswers {
                job.cancel()
                SetAllPersistentWebSocketEnabledResult.Success
            }
            val useCase = AlignPersistentWebSocketWithDefaultUseCase(coreLogic, onAligned = { scheduled++ }) { true }

            job = launch { useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, false))) }
            job.join()

            assertEquals(1, scheduled)
            coVerify(exactly = 1) { setAll(true) }
        }

    @Test
    fun `retry delays are the short ones first, then every ten minutes`() {
        val useCase = AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }

        assertEquals(listOf(5.seconds, 30.seconds, 2.minutes, 10.minutes, 10.minutes), (0..4).map { useCase.retryDelay(it) })
    }

    @Test
    fun `given always-on build, when the write hangs, then the attempt times out and is retried`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } coAnswers {
            delay(10.minutes)
            SetAllPersistentWebSocketEnabledResult.Success
        }
        var scheduled = 0

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic, maxAttempts = 2, onAligned = { scheduled++ }) { true }(
            listOf(userA),
            listOf(PersistentWebSocketStatus(userA, false))
        )

        coVerify(exactly = 2) { setAll(true) }
        assertEquals(0, scheduled)
    }

    @Test
    fun `given always-on build, when scheduling failed after the write and all are on now, then schedule on the next call`() =
        runTest {
            val setAll = setAllUseCase
            coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Success
            var calls = 0
            var scheduled = 0
            val useCase = AlignPersistentWebSocketWithDefaultUseCase(
                coreLogic,
                maxAttempts = 1,
                onAligned = { if (++calls == 1) error("no work manager") else scheduled++ },
            ) { true }

            useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))
            // the own write emitted "on" and cancelled the run before its retry; the next call sees all accounts on
            useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, true)))
            useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, true)))

            assertEquals(1, scheduled)
            coVerify(exactly = 2) { setAll(true) }
        }
}
