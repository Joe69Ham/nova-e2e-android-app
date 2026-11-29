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

package com.wire.kalium.logic.feature.notificationToken

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.data.notification.FakeMetadataDAO
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenDataSource
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_STATE_KEY
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.user.SelfUser
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.AccountBusyException
import com.wire.kalium.logic.feature.UserSessionScope
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import com.wire.kalium.logic.feature.user.ObserveValidAccountsUseCase
import com.wire.kalium.logic.framework.TestUser
import dev.mokkery.answering.returns
import dev.mokkery.answering.throws
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify.VerifyMode
import dev.mokkery.verifySuspend
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SaveNotificationTokenUseCaseTest {

    @Test
    fun aDifferentTokenIsAnnouncedToEveryValidAccountWithItsGeneration() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF, TestUser.SELF.copy(id = UserId("second", "wire.test"))))
        for (transport in listOf("APNS", "APNS_SANDBOX")) {
            assertEquals(Result.Success, fixture.useCase("00ab", transport, "com.wire.prism.ios"))
            assertEquals(transport, fixture.tokens.token?.transport)
            fixture.states().forEach { assertEquals(fixture.generation(), it.tokenGeneration) }
        }
    }

    @Test
    fun aNewTokenIsAnnouncedInOneWriteAndLeavesTheWindowBoundToTheOldGeneration() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF))
        val repository = fixture.repositories.single()
        repository.updateNativePushState<Unit> {
            NativePushStateTransition(it.copy(retryAfterEpochMs = 99, retryClientId = "client", retryGeneration = 0, backoffMs = 5), Unit)
        }
        val writesBefore = fixture.daos.single().writesOf(NATIVE_PUSH_STATE_KEY).size

        fixture.useCase("00ab", "GCM", "sender")

        val state = fixture.states().single()
        assertEquals(fixture.generation(), state.tokenGeneration)
        // Bound to generation 0, so it does not hold back the new token; the backoff keeps growing.
        assertEquals(0L, state.retryGeneration)
        assertEquals(5L, state.backoffMs)
        assertEquals(writesBefore + 1, fixture.daos.single().writesOf(NATIVE_PUSH_STATE_KEY).size)
    }

    @Test
    fun aTokenAfterWipedStorageIsAnnouncedEvenWithASmallerGeneration() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF))
        fixture.tokens.nextFirstGeneration = 1_000
        fixture.useCase("00ab", "GCM", "sender")
        fixture.tokens.wipe()
        fixture.tokens.nextFirstGeneration = 7

        fixture.useCase("11cd", "GCM", "sender")

        assertEquals(7L, fixture.states().single().tokenGeneration)
    }

    @Test
    fun savingTheSameTokenAgainRequestsARegistrationFromEveryAccountAndKeepsTheirWindows() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF, TestUser.SELF.copy(id = UserId("second", "wire.test"))))
        fixture.useCase("00ab", "GCM", "sender")
        fixture.repositories.forEach { repository ->
            repository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(pending = false, retryAfterEpochMs = 99, retryGeneration = 1), Unit)
            }
        }
        val requestIds = fixture.states().map { it.requestId }
        val generation = fixture.generation()

        assertEquals(Result.Success, fixture.useCase("00ab", "GCM", "sender"))

        assertEquals(generation, fixture.generation())
        fixture.states().zip(requestIds).forEach { (state, requestId) ->
            assertTrue(state.pending)
            assertNotEquals(requestId, state.requestId)
            // The window belongs to the generation; the updater still waits for it.
            assertEquals(99L, state.retryAfterEpochMs)
            assertEquals(1L, state.retryGeneration)
            assertEquals(generation, state.tokenGeneration)
        }
    }

    @Test
    fun storageFailureWhileAnnouncingToOneAccountDoesNotSkipTheOthers() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF, TestUser.SELF.copy(id = UserId("second", "wire.test"))))
        fixture.daos.first().failingWrites += NATIVE_PUSH_STATE_KEY

        assertEquals(Result.Success, fixture.useCase("00ab", "GCM", "sender"))
        assertEquals(fixture.generation(), fixture.states().last().tokenGeneration)
    }

    @Test
    fun tokenArrivingBeforeAnyAccountIsStillPersisted() = runTest {
        val fixture = Fixture(emptyList())
        assertEquals(Result.Success, fixture.useCase("00ab", "APNS", "com.wire.prism.ios"))
        assertEquals("00ab", fixture.tokens.token?.token)
        verifySuspend(VerifyMode.not) { fixture.sessions.open(any(), any<UserSessionScope.() -> PushTokenRepository>()) }
    }

    @Test
    fun storageFailureDoesNotScheduleBackendRegistration() = runTest {
        val fixture = Fixture(listOf(TestUser.SELF))
        fixture.tokens.saveFailure = StorageFailure.DataNotFound
        assertEquals(
            Result.Failure.Generic(StorageFailure.DataNotFound),
            fixture.useCase("00ab", "APNS", "com.wire.prism.ios")
        )
        assertNull(fixture.states().single().tokenGeneration)
    }

    @Test
    fun accountAnotherProcessHoldsIsSkippedAndTheOthersAreAnnounced() = runTest {
        val busy = TestUser.SELF.copy(id = UserId("busy", "wire.test"))
        val fixture = Fixture(listOf(TestUser.SELF, busy))
        everySuspend {
            fixture.sessions.open(busy.id, any<UserSessionScope.() -> PushTokenRepository>())
        } throws AccountBusyException("WireShareExt pid=1")

        assertEquals(Result.Success, fixture.useCase("00ab", "APNS", "com.wire.prism.ios"))
        assertEquals(fixture.generation(), fixture.states().first().tokenGeneration)
        assertNull(fixture.states().last().tokenGeneration)
    }

    private class Fixture(accounts: List<SelfUser>) {
        val tokens = FakeNotificationTokenRepository()
        val sessions = mock<UserSessionScopeProvider>()
        private val observeAccounts = mock<ObserveValidAccountsUseCase>()
        val daos = accounts.map { FakeMetadataDAO() }
        val repositories = daos.map { PushTokenDataSource(it) }
        val useCase = SaveNotificationTokenUseCaseImpl(tokens, observeAccounts, sessions)

        init {
            accounts.zip(repositories).forEach { (user, repository) ->
                everySuspend { sessions.open(user.id, any<UserSessionScope.() -> PushTokenRepository>()) } returns repository
            }
            everySuspend { observeAccounts() } returns flowOf(accounts.map { it to null })
        }

        suspend fun states(): List<NativePushState> = repositories.map { (it.getNativePushState() as Either.Right).value }

        fun generation(): Long? = tokens.token?.generation
    }
}
