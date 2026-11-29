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
import com.wire.kalium.logic.data.notification.FakeMetadataDAO
import com.wire.kalium.logic.data.notification.NativePushState
import com.wire.kalium.logic.data.notification.NativePushStateTransition
import com.wire.kalium.logic.data.notification.PushTokenDataSource
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_STATE_KEY
import com.wire.kalium.logic.data.session.SessionRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.user.webSocketStatus.PersistPersistentWebSocketConnectionStatusUseCaseImpl
import com.wire.kalium.common.functional.Either
import dev.mokkery.answering.returns
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify.VerifyMode
import dev.mokkery.verifySuspend
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PersistWebSocketStatusUseCaseTest {

    @Test
    fun givenATrueValue_persistWebSocketInvoked() = runTest {
        val expectedValue = Unit
        val (_, persistPersistentWebSocketConnectionStatusUseCase) = Arrangement()
            .withSuccessfulResponse()
            .arrange()

        val actual = persistPersistentWebSocketConnectionStatusUseCase(true)
        assertEquals(expectedValue, actual)
    }

    @Test
    fun givenStorageFailure_thenDataNotFoundReturned() = runTest {
        // Given
        val storageFailure = StorageFailure.DataNotFound
        val (arrangement, persistPersistentWebSocketConnectionStatusUseCase) = Arrangement()
            .withPersistWebSocketErrorResponse(storageFailure)
            .arrange()

        // When
        persistPersistentWebSocketConnectionStatusUseCase(true)

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any())
        }
    }

    @Test
    fun givenTheUserChangesTheSetting_thenTheAutomaticMarkersAreClearedBeforeTheStatusIsWritten() = runTest {
        for (enabled in listOf(true, false)) {
            val (arrangement, useCase) = Arrangement()
                .withSuccessfulResponse()
                .arrange()
            arrangement.pushTokenRepository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(webSocketAutoEnabled = true, webSocketFallbackPending = true), Unit)
            }

            useCase(enabled)

            val state = arrangement.state()
            assertFalse(state.webSocketAutoEnabled)
            assertFalse(state.webSocketFallbackPending)
            verifySuspend(VerifyMode.exactly(1)) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), enabled) }
        }
    }

    @Test
    fun givenTheMarkerCannotBeCleared_thenTheStatusIsNotWrittenSoItIsNeverMarkedAutomatic() = runTest {
        for (enabled in listOf(true, false)) {
            val (arrangement, useCase) = Arrangement()
                .withSuccessfulResponse()
                .arrange()
            arrangement.pushTokenRepository.updateNativePushState<Unit> {
                NativePushStateTransition(it.copy(webSocketAutoEnabled = true), Unit)
            }
            arrangement.dao.failingWrites += NATIVE_PUSH_STATE_KEY

            useCase(enabled)

            assertTrue(arrangement.state().webSocketAutoEnabled)
            verifySuspend(VerifyMode.exactly(0)) { arrangement.sessionRepository.updatePersistentWebSocketStatus(any(), any()) }
        }
    }

    private class Arrangement {

        val sessionRepository = mock<SessionRepository>()
        val dao = FakeMetadataDAO()
        val pushTokenRepository = PushTokenDataSource(dao)

        val persistPersistentWebSocketConnectionStatusUseCaseImpl =
            PersistPersistentWebSocketConnectionStatusUseCaseImpl(UserId("test", "domain"), sessionRepository, pushTokenRepository)

        suspend fun state(): NativePushState = (pushTokenRepository.getNativePushState() as Either.Right).value

        suspend fun withSuccessfulResponse(): Arrangement {
            everySuspend {
                sessionRepository.updatePersistentWebSocketStatus(any(), any())
            } returns Either.Right(Unit)

            return this
        }

        suspend fun withPersistWebSocketErrorResponse(storageFailure: StorageFailure): Arrangement {
            everySuspend {
                sessionRepository.updatePersistentWebSocketStatus(any(), any())
            } returns Either.Left(storageFailure)
            return this
        }

        fun arrange() = this to persistPersistentWebSocketConnectionStatusUseCaseImpl
    }

}
