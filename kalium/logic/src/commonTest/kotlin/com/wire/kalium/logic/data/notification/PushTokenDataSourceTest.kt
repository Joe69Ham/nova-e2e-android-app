/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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

package com.wire.kalium.logic.data.notification

import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.common.functional.Either
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_STATE_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.SHOULD_UPDATE_FIREBASE_TOKEN_KEY
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PushTokenDataSourceTest {

    private val dao = FakeMetadataDAO()
    private val repository = PushTokenDataSource(dao)

    private suspend fun state(): NativePushState = (repository.getNativePushState() as Either.Right).value

    @Test
    fun aNewAccountMustRegister() = runTest {
        assertEquals(true, repository.observeUpdateFirebaseTokenFlag().first())
        val state = state()
        assertTrue(state.pending)
        assertNull(state.registeredGeneration)
    }

    @Test
    fun theOlderUpdateFlagIsMigratedAndStillNeedsOneRegistration() = runTest {
        dao.insertValue("false", SHOULD_UPDATE_FIREBASE_TOKEN_KEY)
        val state = state()
        assertFalse(state.pending)
        // Nothing was registered by this version: the account registers once anyway.
        assertNull(state.registeredGeneration)
    }

    @Test
    fun everyExplicitRequestGetsANewIdAndAllStateIsOneRecord() = runTest {
        repository.setUpdateFirebaseTokenFlag(true)
        val first = state().requestId
        repository.setUpdateFirebaseTokenFlag(false)
        assertFalse(state().pending)
        repository.setUpdateFirebaseTokenFlag(true)
        assertTrue(state().pending)
        assertNotEquals(first, state().requestId)
        assertEquals(setOf(NATIVE_PUSH_STATE_KEY), dao.writes.map { it.first }.toSet())
    }

    @Test
    fun aTokenSaveAnnouncesItsGenerationAndKeepsWindowsBoundToTheirGeneration() = runTest {
        repository.updateNativePushState<Unit> {
            NativePushStateTransition(it.copy(retryAfterEpochMs = 10, retryClientId = "c", retryGeneration = 2, backoffMs = 7), Unit)
        }
        val writes = dao.writes.size
        // Late announcement of the token a window was already stored for: the window stays.
        repository.onNotificationTokenSaved(2)
        assertEquals(writes + 1, dao.writes.size)
        val state = state()
        assertEquals(2L, state.tokenGeneration)
        assertEquals(10L, state.retryAfterEpochMs)
        assertEquals(2L, state.retryGeneration)
        assertEquals(7L, state.backoffMs)

        // The same generation changes nothing.
        repository.onNotificationTokenSaved(2)
        assertEquals(writes + 1, dao.writes.size)
    }

    @Test
    fun aSmallerGenerationIsStillANewToken() = runTest {
        // Generations start at a random value when the token storage is created again, so they are never ordered.
        repository.onNotificationTokenSaved(900)
        repository.onNotificationTokenSaved(5)
        assertEquals(5L, state().tokenGeneration)
    }

    @Test
    fun transitionsOfOneAccountAreSerialized() = runTest {
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        launch {
            repository.updateNativePushState<Unit> {
                inside.complete(Unit)
                release.await()
                NativePushStateTransition(it.copy(backoffMs = 1), Unit)
            }
        }
        runCurrent()
        assertTrue(inside.isCompleted)
        launch { repository.onNotificationTokenSaved(3) }
        runCurrent()
        // The second transition waits and then sees the first one's result.
        assertNull(state().tokenGeneration)
        release.complete(Unit)
        runCurrent()
        assertEquals(1L, state().backoffMs)
        assertEquals(3L, state().tokenGeneration)
    }

    @Test
    fun anUnchangedStateIsNotWritten() = runTest {
        repository.updateNativePushState<Unit> { NativePushStateTransition(it, Unit) }
        repository.updateNativePushState<Unit> { NativePushStateTransition(null, Unit) }
        assertEquals(emptyList(), dao.writes)
    }

    @Test
    fun aBrokenRecordReadsAsANewAccount() = runTest {
        dao.insertValue("garbage", NATIVE_PUSH_STATE_KEY)
        assertTrue(state().pending)
        assertNull(state().registeredClientId)
    }

    @Test
    fun aRecordWithTheFormerForcedAtRuntimeFieldIsStillRead() = runTest {
        dao.insertValue(
            """{"pending":false,"webSocketTarget":true,"webSocketTargetByBuildDefault":true,""" +
                """"webSocketTargetForcedAtRuntime":true,"webSocketSettingRevision":3}""",
            NATIVE_PUSH_STATE_KEY
        )
        val state = state()
        assertFalse(state.pending)
        assertEquals(true, state.webSocketTarget)
        assertTrue(state.webSocketTargetByBuildDefault)
        assertEquals(3L, state.webSocketSettingRevision)
    }

    @Test
    fun readAndWriteFailuresAreReported() = runTest {
        dao.failingWrites += NATIVE_PUSH_STATE_KEY
        val write = repository.setUpdateFirebaseTokenFlag(true)
        assertIs<StorageFailure.Generic>((write as Either.Left).value)

        dao.failingReads += NATIVE_PUSH_STATE_KEY
        var ran = false
        val read = repository.updateNativePushState<Unit> { ran = true; NativePushStateTransition(null, Unit) }
        assertIs<Either.Left<*>>(read)
        assertFalse(ran)
    }
}
