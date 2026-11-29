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

package com.wire.kalium.logic.feature.user

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.notification.FakeMetadataDAO
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenDataSource
import com.wire.kalium.logic.data.notification.PushTokenRepository
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.AccountBusyException
import com.wire.kalium.logic.feature.UserSessionScope
import com.wire.kalium.logic.feature.UserSessionScopeProvider
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultResult
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultUseCaseImpl
import com.wire.kalium.logic.feature.user.webSocketStatus.SetAllPersistentWebSocketEnabledResult
import com.wire.kalium.logic.feature.user.webSocketStatus.SetPersistentWebSocketForAllUsersUseCaseImpl
import dev.mokkery.answering.calls
import dev.mokkery.answering.returns
import dev.mokkery.answering.throws
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SetPersistentWebSocketForAllUsersUseCaseTest {

    @Test
    fun givenMdmEnforcesTheWebSocket_thenEveryAccountForgetsTheAutomaticMarkerBeforeTheBulkWrite() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test"), UserId("b", "wire.test")))
        fixture.repositories.forEach { repository ->
            repository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(webSocketAutoEnabled = true, webSocketFallbackPending = true), Unit)
            }
        }

        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, fixture.useCase(true))

        assertTrue(fixture.bulkEnabled == true)
        assertTrue(fixture.markersClearedBeforeBulk)
        fixture.states().forEach {
            assertFalse(it.webSocketAutoEnabled)
            assertFalse(it.webSocketFallbackPending)
        }
    }

    @Test
    fun givenAnAccountIsBusy_thenOnlyTheOthersAreWrittenAndTheFailureIsReturned() = runTest {
        val busy = UserId("busy", "wire.test")
        val free = UserId("free", "wire.test")
        val fixture = Fixture(listOf(busy, free))
        everySuspend { fixture.sessions.open(busy, any<UserSessionScope.() -> PushTokenRepository>()) } throws AccountBusyException(null)
        fixture.repositories.last().updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketAutoEnabled = true), Unit) }

        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
        assertFalse(fixture.states().last().webSocketAutoEnabled)
        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(free to true), fixture.accountWrites)
    }

    @Test
    fun givenTheMarkerOfAnAccountCannotBeCleared_thenItsSettingIsNotWritten() = runTest {
        val broken = UserId("broken", "wire.test")
        val fine = UserId("fine", "wire.test")
        val fixture = Fixture(listOf(broken, fine))
        fixture.repositories.forEach { repository ->
            repository.updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketAutoEnabled = true), Unit) }
        }
        fixture.daos.first().failingWrites += PushTokenDataSource.NATIVE_PUSH_STATE_KEY

        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
        // The broken account keeps its marker, but MDM did not write its status: it stays the app's own fallback.
        assertTrue(fixture.states().first().webSocketAutoEnabled)
        assertFalse(fixture.states().last().webSocketAutoEnabled)
        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(fine to true), fixture.accountWrites)
    }

    @Test
    fun givenTheAccountsCannotBeRead_thenNothingIsWritten() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        everySuspend { fixture.sessionRepository.allValidSessions() } returns Either.Left(StorageFailure.DataNotFound)

        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
        assertNull(fixture.bulkEnabled)
        assertEquals(emptyMap(), fixture.accountWrites)
    }

    @Test
    fun givenTheBulkWriteFails_thenTheFailureIsReturned() = runTest {
        val fixture = Fixture(emptyList())
        everySuspend { fixture.sessionRepository.setAllPersistentWebSocketEnabled(any()) } returns Either.Left(StorageFailure.DataNotFound)
        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
    }

    @Test
    fun givenTheBuildDefault_whenAligned_thenEveryAccountIsOnWithoutAnMdmRecordOrUserOffAndKeepsTheAppMarkers() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test"), UserId("b", "wire.test")))
        fixture.repositories.forEach { repository ->
            repository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(webSocketAutoEnabled = true, webSocketUserOff = true), Unit)
            }
        }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase())

        assertEquals(true, fixture.bulkEnabled)
        fixture.states().forEach {
            assertNull(it.webSocketMdm)
            assertFalse(it.webSocketUserOff)
            assertTrue(it.webSocketAutoEnabled)
            assertNull(it.webSocketTarget)
        }
    }

    @Test
    fun givenMdmSetSomeAccounts_whenAligned_thenOnlyTheOthersAreWrittenAndTheMdmAccountsStayUnchanged() = runTest {
        val mdmOff = UserId("mdmOff", "wire.test")
        val mdmOn = UserId("mdmOn", "wire.test")
        val free = UserId("free", "wire.test")
        val fixture = Fixture(listOf(mdmOff, mdmOn, free))
        fixture.repositories[0].updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketMdm = false), Unit) }
        fixture.repositories[1].updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketMdm = true), Unit) }
        val before = fixture.states()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase())

        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(free to true), fixture.accountWrites)
        assertEquals(before.take(2), fixture.states().take(2))
        assertNull(fixture.states()[2].webSocketTarget)
        assertNull(fixture.states()[2].webSocketMdm)
    }

    @Test
    fun givenTheBuildDefaultIsNotForced_whenAligned_thenNothingIsReadOrWritten() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")), forcedByBuildDefault = false)
        fixture.repositories.first().updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketUserOff = true), Unit) }
        val before = fixture.states()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.NotForced, fixture.alignUseCase())

        assertNull(fixture.bulkEnabled)
        assertEquals(emptyMap(), fixture.accountWrites)
        assertEquals(before, fixture.states())
        assertTrue(fixture.states().first().webSocketUserOff)
    }

    @Test
    fun givenAnAccountIsBusy_whenAligned_thenAPartialFailureIsReturnedAndTheOthersAreOn() = runTest {
        val busy = UserId("busy", "wire.test")
        val free = UserId("free", "wire.test")
        val fixture = Fixture(listOf(busy, free))
        everySuspend { fixture.sessions.open(busy, any<UserSessionScope.() -> PushTokenRepository>()) } throws AccountBusyException(null)

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase())

        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(free to true), fixture.accountWrites)
        assertNull(fixture.states().first().webSocketTarget)
        assertNull(fixture.states().last().webSocketTarget)
    }

    @Test
    fun givenAStatusWriteFailsAfterAnAccountWasSkipped_whenAligned_thenAFailureIsReturnedAndTheTargetStays() = runTest {
        val mdm = UserId("mdm", "wire.test")
        val broken = UserId("broken", "wire.test")
        val fixture = Fixture(listOf(mdm, broken))
        fixture.repositories.first().updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketMdm = false), Unit) }
        everySuspend { fixture.sessionRepository.updatePersistentWebSocketStatus(broken, any()) } returns
                Either.Left(StorageFailure.DataNotFound)

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase())

        // Written by the account's PushTokenUpdater at its next start.
        assertEquals(true, fixture.states().last().webSocketTarget)
        assertNull(fixture.states().first().webSocketTarget)
    }

    @Test
    fun givenReadingTheAccountsThrows_whenAligned_thenAFailureIsReturnedInsteadOfTheException() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        everySuspend { fixture.sessionRepository.allValidSessions() } throws IllegalStateException("broken")

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase())
        assertNull(fixture.bulkEnabled)
    }

    @Test
    fun givenReadingTheAccountsThrows_whenMdmIsApplied_thenAFailureIsReturnedInsteadOfTheException() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        everySuspend { fixture.sessionRepository.allValidSessions() } throws IllegalStateException("broken")

        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
        assertNull(fixture.bulkEnabled)
    }

    private class Fixture(users: List<UserId>, forcedByBuildDefault: Boolean = true) {
        val sessionRepository = mock<SessionRepository>()
        val sessions = mock<UserSessionScopeProvider>()
        val daos = users.map { FakeMetadataDAO() }
        val repositories = daos.map { PushTokenDataSource(it) }
        var bulkEnabled: Boolean? = null
        val accountWrites = mutableMapOf<UserId, Boolean>()
        var markersClearedBeforeBulk = false
        val useCase = SetPersistentWebSocketForAllUsersUseCaseImpl(sessionRepository, sessions, Mutex())
        val alignUseCase = AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(sessionRepository, sessions, forcedByBuildDefault, Mutex())

        init {
            everySuspend { sessionRepository.allValidSessions() } returns Either.Right(users.map { AccountInfo.Valid(it) })
            everySuspend { sessionRepository.setAllPersistentWebSocketEnabled(any()) } calls { (enabled: Boolean) ->
                markersClearedBeforeBulk = states().none { it.webSocketAutoEnabled }
                bulkEnabled = enabled
                Either.Right(Unit)
            }
            everySuspend { sessionRepository.updatePersistentWebSocketStatus(any(), any()) } calls { (userId: UserId, enabled: Boolean) ->
                accountWrites[userId] = enabled
                Either.Right(Unit)
            }
            users.zip(repositories).forEach { (user, repository) ->
                everySuspend { sessions.open(user, any<UserSessionScope.() -> PushTokenRepository>()) } returns repository
            }
        }

        suspend fun states(): List<NativePushState> = repositories.map { (it.getNativePushState() as Either.Right).value }
    }
}
