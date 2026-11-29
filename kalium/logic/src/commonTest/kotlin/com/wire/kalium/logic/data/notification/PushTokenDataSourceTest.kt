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
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_RETRY_AFTER_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NATIVE_PUSH_RETRY_BACKOFF_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.NOTIFICATION_TOKEN_REFRESH_KEY
import com.wire.kalium.logic.data.notification.PushTokenDataSource.Companion.SHOULD_UPDATE_FIREBASE_TOKEN_KEY
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class PushTokenDataSourceTest {

    private val dao = FakeMetadataDAO()
    private val repository = PushTokenDataSource(dao)

    @Test
    fun absentUpdateFlagMeansANewAccountThatMustRegister() = runTest {
        assertEquals(true, repository.observeUpdateFirebaseTokenFlag().first())
        repository.setUpdateFirebaseTokenFlag(false)
        assertEquals(false, repository.observeUpdateFirebaseTokenFlag().first())
        assertEquals(listOf<String?>("false"), dao.writesOf(SHOULD_UPDATE_FIREBASE_TOKEN_KEY))
    }

    @Test
    fun retryWindowStoresBackoffBeforeDeadlineAndRefreshKeepsTheBackoff() = runTest {
        val retryAfter = Instant.fromEpochMilliseconds(1_800_000_000_000)
        assertEquals(Either.Right(Unit), repository.setNativePushRetryWindow(retryAfter, 2.days))
        assertEquals(listOf(NATIVE_PUSH_RETRY_BACKOFF_KEY, NATIVE_PUSH_RETRY_AFTER_KEY), dao.writes.map { it.first })
        assertEquals(retryAfter, repository.observeNativePushRetryAfter().first())
        assertEquals(Either.Right(2.days), repository.getNativePushRetryBackoff())

        repository.allowNativePushRetryNow()
        assertNull(repository.observeNativePushRetryAfter().first())
        assertEquals(Either.Right(2.days), repository.getNativePushRetryBackoff())

        repository.clearNativePushRetryWindow()
        assertEquals(Either.Right(null), repository.getNativePushRetryBackoff())
    }

    @Test
    fun brokenStoredValuesReadAsNoWindow() = runTest {
        dao.insertValue("garbage", NATIVE_PUSH_RETRY_AFTER_KEY)
        dao.insertValue("", NATIVE_PUSH_RETRY_BACKOFF_KEY)
        assertNull(repository.observeNativePushRetryAfter().first())
        assertEquals(Either.Right(null), repository.getNativePushRetryBackoff())
    }

    @Test
    fun failedWriteIsReportedAsStorageFailure() = runTest {
        dao.failingWrites += NATIVE_PUSH_RETRY_AFTER_KEY
        val result = repository.setNativePushRetryWindow(Instant.fromEpochMilliseconds(1), 1.days)
        assertIs<StorageFailure.Generic>((result as Either.Left).value)
        // The backoff written first survives, so the next rejection still grows the window.
        assertEquals(Either.Right(1.days), repository.getNativePushRetryBackoff())
        assertNull(repository.observeNativePushRetryAfter().first())
    }

    @Test
    fun everyTokenRefreshChangesTheRefreshId() = runTest {
        repository.markNotificationTokenRefreshed()
        val first = repository.observeNotificationTokenRefreshes().first()
        repository.markNotificationTokenRefreshed()
        assertNotEquals(first, repository.observeNotificationTokenRefreshes().first())
        assertEquals(2, dao.writesOf(NOTIFICATION_TOKEN_REFRESH_KEY).size)
    }

    @Test
    fun markersDefaultToFalseAndArePerRepository() = runTest {
        assertEquals(Either.Right(false), repository.isNativePushLegacyRecoveryDone())
        assertEquals(Either.Right(false), repository.isWebSocketFallbackPending())
        repository.setNativePushLegacyRecoveryDone()
        repository.setWebSocketFallbackPending(true)
        assertEquals(Either.Right(true), repository.isNativePushLegacyRecoveryDone())
        assertEquals(Either.Right(true), repository.isWebSocketFallbackPending())
        assertEquals(Either.Right(false), PushTokenDataSource(FakeMetadataDAO()).isNativePushLegacyRecoveryDone())
        repository.setWebSocketFallbackPending(false)
        assertEquals(Either.Right(false), repository.isWebSocketFallbackPending())
    }
}
