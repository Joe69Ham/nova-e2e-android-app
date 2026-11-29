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
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AlignPersistentWebSocketWithDefaultUseCaseTest {

    private val userA = UserId("a", "e2e.novaos.cloud")
    private val userB = UserId("b", "e2e.novaos.cloud")
    private val userGone = UserId("gone", "e2e.novaos.cloud")
    private val coreLogic: CoreLogic = mockk(relaxed = true)
    private val setAllUseCase get() = coreLogic.getGlobalScope().setAllPersistentWebSocketEnabled

    @Test
    fun `given always-on build, when a valid account stored off, then turn the stored value on and never off`() = runTest {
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

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { setAll(true) }
    }

    @Test
    fun `given always-on build, when the storage reports a failure, then it is only logged`() = runTest {
        val setAll = setAllUseCase
        coEvery { setAll(true) } returns SetAllPersistentWebSocketEnabledResult.Failure(StorageFailure.DataNotFound)

        AlignPersistentWebSocketWithDefaultUseCase(coreLogic) { true }(listOf(userA), listOf(PersistentWebSocketStatus(userA, false)))

        coVerify(exactly = 1) { setAll(true) }
    }
}
