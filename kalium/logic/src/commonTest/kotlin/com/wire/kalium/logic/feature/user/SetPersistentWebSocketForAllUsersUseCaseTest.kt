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
import com.wire.kalium.logic.feature.user.webSocketStatus.withBuildDefaultWebSocket
import com.wire.kalium.logic.feature.user.webSocketStatus.withWebSocketSetting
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
import kotlin.test.assertFailsWith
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
    fun givenTheBuildDefault_whenAligned_thenEveryAccountIsOnWithoutAnMdmRecordAndKeepsTheUserOffAndTheAppMarkers() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test"), UserId("b", "wire.test")))
        fixture.repositories.forEach { repository ->
            repository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(webSocketAutoEnabled = true, webSocketUserOff = true), Unit)
            }
        }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertEquals(true, fixture.bulkEnabled)
        fixture.states().forEach {
            assertNull(it.webSocketMdm)
            // Joe's rule: the user's "off" is never cleared by the app.
            assertTrue(it.webSocketUserOff)
            assertTrue(it.webSocketAutoEnabled)
            assertNull(it.webSocketTarget)
            assertFalse(it.webSocketTargetByBuildDefault)
        }
    }

    @Test
    fun givenAnAccountIsAddedAfterTheAccountsWereRead_whenAligned_thenTheBulkWriteCoversOnlyTheCheckedAccounts() = runTest {
        val a = UserId("a", "wire.test")
        val b = UserId("b", "wire.test")
        val added = UserId("added", "wire.test")
        val fixture = Fixture(listOf(a, b))
        var reads = 0
        everySuspend { fixture.sessionRepository.allValidSessions() } calls {
            reads++
            // Every later read already sees the new account; the write must not pick it up.
            Either.Right((if (reads == 1) listOf(a, b) else listOf(a, b, added)).map { AccountInfo.Valid(it) })
        }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertEquals(1, reads)
        assertFalse(fixture.bulkAllAccounts)
        assertEquals(listOf(a, b), fixture.bulkUsers)
        assertEquals(true, fixture.bulkEnabled)
    }

    @Test
    fun givenAnAccountIsAddedAfterTheAccountsWereRead_whenMdmIsApplied_thenTheBulkWriteCoversEveryValidAccountAsBefore() = runTest {
        val a = UserId("a", "wire.test")
        val added = UserId("added", "wire.test")
        val fixture = Fixture(listOf(a))
        var reads = 0
        everySuspend { fixture.sessionRepository.allValidSessions() } calls {
            reads++
            Either.Right((if (reads == 1) listOf(a) else listOf(a, added)).map { AccountInfo.Valid(it) })
        }

        assertEquals(SetAllPersistentWebSocketEnabledResult.Success, fixture.useCase(false))

        // As before this branch: one write of every account valid when it runs, not of a list read before.
        assertTrue(fixture.bulkAllAccounts)
        assertNull(fixture.bulkUsers)
        assertEquals(false, fixture.bulkEnabled)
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

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(free to true), fixture.accountWrites)
        assertEquals(before.take(2), fixture.states().take(2))
        assertNull(fixture.states()[2].webSocketTarget)
        assertNull(fixture.states()[2].webSocketMdm)
    }

    @Test
    fun givenTheBuildDefaultIsNotForced_whenAligned_thenNothingIsReadOrWritten() = runTest {
        // Only the runtime value decides: also with the fixed build value set, `forced = false` aligns nothing.
        val fixture = Fixture(listOf(UserId("a", "wire.test")), forcedByBuildDefault = true)
        fixture.repositories.first().updateNativePushState<Unit> { NativePushStateTransition(it.copy(webSocketUserOff = true), Unit) }
        val before = fixture.states()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.NotForced, fixture.alignUseCase(forced = false))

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

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase(forced = true))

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

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase(forced = true))

        // Written by the account's PushTokenUpdater at its next start, while the build default still forces it.
        assertEquals(true, fixture.states().last().webSocketTarget)
        assertTrue(fixture.states().last().webSocketTargetByBuildDefault)
        assertNull(fixture.states().first().webSocketTarget)
    }

    @Test
    fun givenAnUnwrittenUserOrMdmTarget_whenAligned_thenTheAccountIsSkippedAndTheTargetStaysAsItIs() = runTest {
        val userOff = UserId("userOff", "wire.test")
        val free = UserId("free", "wire.test")
        val fixture = Fixture(listOf(userOff, free))
        // A user "off" whose status write failed: recorded as target, not written yet.
        fixture.repositories.first().updateNativePushState<Unit> {
            NativePushStateTransition(it.withWebSocketSetting(enabled = false, byMdm = false), Unit)
        }
        val before = fixture.states().first()

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertNull(fixture.bulkEnabled)
        assertEquals(mapOf(free to true), fixture.accountWrites)
        assertEquals(before, fixture.states().first())
        assertEquals(false, fixture.states().first().webSocketTarget)
        assertFalse(fixture.states().first().webSocketTargetByBuildDefault)
    }

    @Test
    fun givenAnUnwrittenTargetOfTheBuildDefault_whenAlignedAgain_thenItIsReplacedAndWritten() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        fixture.repositories.first().updateNativePushState<Unit> {
            NativePushStateTransition(it.withBuildDefaultWebSocket(forcedAtRuntime = false), Unit)
        }

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertEquals(true, fixture.bulkEnabled)
        assertNull(fixture.states().first().webSocketTarget)
    }

    @Test
    fun givenOnlyTheAppForcesTheWebSocketAtRuntime_whenAligned_thenItIsOnAndAnUnwrittenTargetIsMarkedAsForcedAtRuntime() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")), forcedByBuildDefault = false)
        everySuspend { fixture.sessionRepository.setPersistentWebSocketEnabled(any(), any()) } returns
                Either.Left(StorageFailure.DataNotFound)

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase(forced = true))

        val state = fixture.states().first()
        assertEquals(true, state.webSocketTarget)
        assertTrue(state.webSocketTargetByBuildDefault)
        assertTrue(state.webSocketTargetForcedAtRuntime)
        assertNull(state.webSocketMdm)
    }

    @Test
    fun givenOnlyTheAppForcesTheWebSocketAtRuntime_whenAligned_thenEveryAccountIsOn() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test"), UserId("b", "wire.test")), forcedByBuildDefault = false)

        assertEquals(AlignPersistentWebSocketWithBuildDefaultResult.Success, fixture.alignUseCase(forced = true))

        assertEquals(true, fixture.bulkEnabled)
        fixture.states().forEach {
            assertNull(it.webSocketTarget)
            assertFalse(it.webSocketTargetForcedAtRuntime)
        }
    }

    @Test
    fun givenTheFixedBuildDefault_whenAlignedAndTheWriteFails_thenTheTargetIsNotMarkedAsForcedAtRuntime() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")), forcedByBuildDefault = true)
        everySuspend { fixture.sessionRepository.setPersistentWebSocketEnabled(any(), any()) } returns
                Either.Left(StorageFailure.DataNotFound)

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase(forced = true))

        val state = fixture.states().first()
        assertEquals(true, state.webSocketTarget)
        assertTrue(state.webSocketTargetByBuildDefault)
        assertFalse(state.webSocketTargetForcedAtRuntime)
    }

    @Test
    fun givenReadingTheAccountsThrows_whenAligned_thenAFailureIsReturnedInsteadOfTheException() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        everySuspend { fixture.sessionRepository.allValidSessions() } throws IllegalStateException("broken")

        assertIs<AlignPersistentWebSocketWithBuildDefaultResult.Failure>(fixture.alignUseCase(forced = true))
        assertNull(fixture.bulkEnabled)
    }

    @Test
    fun givenReadingTheAccountsThrows_whenMdmIsApplied_thenTheExceptionIsThrownAsBefore() = runTest {
        val fixture = Fixture(listOf(UserId("a", "wire.test")))
        everySuspend { fixture.sessionRepository.allValidSessions() } throws IllegalStateException("broken")

        assertFailsWith<IllegalStateException> { fixture.useCase(true) }
        assertNull(fixture.bulkEnabled)
    }

    private class Fixture(users: List<UserId>, forcedByBuildDefault: Boolean = true) {
        val sessionRepository = mock<SessionRepository>()
        val sessions = mock<UserSessionScopeProvider>()
        val daos = users.map { FakeMetadataDAO() }
        val repositories = daos.map { PushTokenDataSource(it) }
        var bulkEnabled: Boolean? = null
        var bulkUsers: List<UserId>? = null
        var bulkAllAccounts = false
        val accountWrites = mutableMapOf<UserId, Boolean>()
        var markersClearedBeforeBulk = false
        val useCase = SetPersistentWebSocketForAllUsersUseCaseImpl(sessionRepository, sessions, Mutex())
        val alignUseCase = AlignPersistentWebSocketWithBuildDefaultUseCaseImpl(sessionRepository, sessions, forcedByBuildDefault, Mutex())

        init {
            everySuspend { sessionRepository.allValidSessions() } returns Either.Right(users.map { AccountInfo.Valid(it) })
            everySuspend { sessionRepository.setAllPersistentWebSocketEnabled(any()) } calls { (enabled: Boolean) ->
                markersClearedBeforeBulk = states().none { it.webSocketAutoEnabled }
                bulkAllAccounts = true
                bulkEnabled = enabled
                Either.Right(Unit)
            }
            everySuspend {
                sessionRepository.setPersistentWebSocketEnabled(any(), any())
            } calls { (userIds: List<UserId>, enabled: Boolean) ->
                markersClearedBeforeBulk = states().none { it.webSocketAutoEnabled }
                bulkUsers = userIds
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
