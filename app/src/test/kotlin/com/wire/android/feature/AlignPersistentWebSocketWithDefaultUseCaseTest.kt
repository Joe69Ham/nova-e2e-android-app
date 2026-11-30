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
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AlignPersistentWebSocketWithDefaultUseCaseTest {

    private val userA = UserId("a", "e2e.novaos.cloud")
    private val userB = UserId("b", "e2e.novaos.cloud")
    private val coreLogic: CoreLogic = mockk(relaxed = true)
    private val alignUseCase get() = coreLogic.getGlobalScope().alignPersistentWebSocketWithBuildDefault

    @Test
    fun `given always-on build, when a valid account stored off, then align with forced true`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(
            listOf(userA, userB),
            listOf(PersistentWebSocketStatus(userA, false), PersistentWebSocketStatus(userB, true))
        )

        val align = alignUseCase
        coVerify(exactly = 1) { align(true) }
        coVerify(exactly = 0) { align(false) }
    }

    @Test
    fun `given always-on build, when all valid accounts are already on, then still align (every start clears stale markers)`() =
        runTest {
            AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, true)))

            val align = alignUseCase
            coVerify(exactly = 1) { align(true) }
        }

    @Test
    fun `given build where the connection is optional, then pass forced false and change nothing in the app`() = runTest {
        val align = alignUseCase
        coEvery { align(false) } returns AlignPersistentWebSocketWithBuildDefaultResult.NotForced

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { false }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { align(false) }
        coVerify(exactly = 0) { align(true) }
    }

    @Test
    fun `given always-on build, when there are no valid accounts, then do not call`() = runTest {
        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(emptyList(), listOf(PersistentWebSocketStatus(userA, false)))

        val align = alignUseCase
        coVerify(exactly = 0) { align(any()) }
    }

    @Test
    fun `given always-on build, when aligning throws, then the error is caught`() = runTest {
        val align = alignUseCase
        coEvery { align(true) } throws IllegalStateException("db")

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { align(true) }
    }

    @Test
    fun `given always-on build, when the storage reports a failure, then it is only logged`() = runTest {
        val align = alignUseCase
        coEvery { align(true) } returns AlignPersistentWebSocketWithBuildDefaultResult.Failure(StorageFailure.DataNotFound)

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { align(true) }
    }

    @Test
    fun `given always-on build, when the runtime value changes between calls, then each call passes the current value`() = runTest {
        var alwaysOn = true
        val useCase = AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { alwaysOn }
        useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))
        alwaysOn = false
        useCase(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        val align = alignUseCase
        coVerify(exactly = 1) { align(true) }
        coVerify(exactly = 1) { align(false) }
    }
}
