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
package com.wire.android.services

import android.app.Application
import android.content.Context
import com.wire.android.config.TestDispatcherProvider
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlayingAudioMessageServiceRestartTest {

    @After
    fun resetServiceFlag() {
        PlayingAudioMessageService.isServiceStarted = false
    }

    @Test
    fun givenPlaybackOfAWasStopping_whenBStartsImmediately_thenBsServiceStartIsDelivered() {
        val context = mockk<Context>(relaxed = true)
        every { context.packageName } returns "com.wire.test"
        var starts = 0
        every { context.startService(any()) } answers { starts += 1; null }
        every { context.startForegroundService(any()) } answers { starts += 1; null }
        val manager = ServicesManager(context, TestDispatcherProvider())
        PlayingAudioMessageService.isServiceStarted = true

        manager.stopPlayingAudioMessageService()
        assertFalse(PlayingAudioMessageService.isServiceStarted)
        assertEquals(0, starts)

        manager.startPlayingAudioMessageService()

        assertEquals(1, starts)
    }

    @Test
    fun givenPlayback_whenTheTaskIsRemoved_thenThePlayerStopsAndTheServiceStopsItself() {
        val service = Robolectric.buildService(PlayingAudioMessageService::class.java).get()
        val player = mockk<ConversationAudioMessagePlayer>(relaxed = true)
        service.audioMessagePlayer = player

        service.onTaskRemoved(null)

        verify(exactly = 1) { player.stopBecauseTaskRemoved() }
        assertTrue(shadowOf(service).isStoppedBySelf())
    }
}
