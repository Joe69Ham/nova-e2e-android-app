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

import android.app.Service
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayingAudioMessageServicePolicyTest {

    @Test
    fun givenNoActivePlayback_whenDecidingTheNotification_thenItIsRemoved() {
        assertEquals(
            PlayingAudioServiceCommand.StopAndRemoveNotification,
            playingAudioServiceCommand(hasActivePlayback = false, shownMessageId = null, activeMessageId = null),
        )
        assertEquals(
            PlayingAudioServiceCommand.StopAndRemoveNotification,
            playingAudioServiceCommand(hasActivePlayback = false, shownMessageId = "message", activeMessageId = "message"),
        )
    }

    @Test
    fun givenTheForegroundMessage_whenDecidingTheNotification_thenTheCurrentMessageIsShown() {
        assertEquals(
            PlayingAudioServiceCommand.ShowCurrent,
            playingAudioServiceCommand(hasActivePlayback = true, shownMessageId = "message", activeMessageId = "message"),
        )
    }

    @Test
    fun givenActivePlaybackWithoutThatMessageYet_whenDecidingTheNotification_thenTheServiceKeepsWaiting() {
        assertEquals(
            PlayingAudioServiceCommand.KeepWaiting,
            playingAudioServiceCommand(hasActivePlayback = true, shownMessageId = null, activeMessageId = "message"),
        )
        assertEquals(
            PlayingAudioServiceCommand.KeepWaiting,
            playingAudioServiceCommand(hasActivePlayback = true, shownMessageId = "other", activeMessageId = "message"),
        )
    }

    @Test
    fun givenANewerPlayback_whenRecheckingAStopDecision_thenTheStopDoesNotApply() {
        assertFalse(playingAudioStopStillApplies(hasActivePlayback = true))
        assertTrue(playingAudioStopStillApplies(hasActivePlayback = false))
    }

    @Test
    fun givenPlaybackLivesInMemory_whenTheProcessRestartsTheService_thenItDoesNotStick() {
        assertEquals(Service.START_NOT_STICKY, PLAYING_AUDIO_SERVICE_START_MODE)

        val source = serviceSource()
        val startCommand = source.indexOf("override fun onStartCommand")
        val foreground = source.indexOf("ensureForegroundStarted()", startCommand)
        val playbackFlow = source.indexOf("playingAudioMessageFlow", startCommand)
        assertTrue(startCommand >= 0)
        assertTrue(foreground in 0 until playbackFlow)
        assertTrue(source.contains("PLAYING_AUDIO_SERVICE_START_MODE"))
        assertTrue(source.contains("playingAudioStopStillApplies("))
        assertTrue(source.contains("stopSelf(startId)"))
        assertTrue(source.contains("restartForActivePlayback()"))
        assertTrue(source.contains("playingAudioServiceCommand("))
        assertFalse(source.contains("Service.START_STICKY"))
        assertFalse(source.contains("generateForegroundNotification(null)"))
        assertFalse(source.contains("START_STICKY"))
    }

    private fun serviceSource(): String {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main/kotlin").isDirectory }
        return File(
            root,
            "app/src/main/kotlin/com/wire/android/services/PlayingAudioMessageService.kt",
        ).readText()
    }
}
