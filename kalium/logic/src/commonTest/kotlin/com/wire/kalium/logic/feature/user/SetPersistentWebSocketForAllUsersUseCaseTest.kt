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
    fun givenAnAccountIsBusy_thenTheOthersAreStillUpdatedAndTheBulkWriteHappens() = runTest {
        val busy = UserId("busy", "wire.test")
        val fixture = Fixture(listOf(busy, UserId("free", "wire.test")))
        everySuspend { fixture.sessions.open(busy, any<UserSessionScope.() -> PushTokenRepository>()) } throws AccountBusyException(null)
        fixture.repositories.last().updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketAutoEnabled = true), Unit) }

        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, fixture.useCase(true))
        assertFalse(fixture.states().last().webSocketAutoEnabled)
        assertTrue(fixture.bulkEnabled == true)
    }

    @Test
    fun givenTheBulkWriteFails_thenTheFailureIsReturned() = runTest {
        val fixture = Fixture(emptyList())
        everySuspend { fixture.sessionRepository.setAllPersistentWebSocketEnabled(any()) } returns Either.Left(StorageFailure.DataNotFound)
        assertIs<SetAllPersistentWebSocketEnabledResult.Failure>(fixture.useCase(true))
    }

    private class Fixture(users: List<UserId>) {
        val sessionRepository = mock<SessionRepository>()
        val sessions = mock<UserSessionScopeProvider>()
        val repositories = users.map { PushTokenDataSource(FakeMetadataDAO()) }
        var bulkEnabled: Boolean? = null
        var markersClearedBeforeBulk = false
        val useCase = SetPersistentWebSocketForAllUsersUseCaseImpl(sessionRepository, sessions, Mutex())

        init {
            everySuspend { sessionRepository.allValidSessions() } returns Either.Right(users.map { AccountInfo.Valid(it) })
            everySuspend { sessionRepository.setAllPersistentWebSocketEnabled(any()) } calls { (enabled: Boolean) ->
                markersClearedBeforeBulk = states().none { it.webSocketAutoEnabled }
                bulkEnabled = enabled
                Either.Right(Unit)
            }
            users.zip(repositories).forEach { (user, repository) ->
                everySuspend { sessions.open(user, any<UserSessionScope.() -> PushTokenRepository>()) } returns repository
            }
        }

        suspend fun states(): List<NativePushState> = repositories.map { (it.getNativePushState() as Either.Right).value }
    }
}
