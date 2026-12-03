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
package com.wire.android.ui.calling.common

import com.wire.android.ui.calling.ongoing.participantsview.participantSpeakerState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovaHaloFormatTest {

    @Test
    fun givenSecondsOnly_thenMinutesAndSeconds() {
        assertEquals("00:07", novaHaloFormatDuration(7))
    }

    @Test
    fun givenFourMinutes_thenLikeTheDesign() {
        assertEquals("04:27", novaHaloFormatDuration(267))
    }

    @Test
    fun givenMoreThanOneHour_thenHoursFirst() {
        assertEquals("1:02:03", novaHaloFormatDuration(3723))
    }

    @Test
    fun givenANarrowPhone_thenButtonsWrapAndTheStageScrolls() {
        assertEquals(5, novaHaloButtonsPerRow(272f))
        assertEquals(2, novaHaloButtonRowCount(buttonCount = 6, perRow = novaHaloButtonsPerRow(272f)))
        assertEquals(1, novaHaloButtonRowCount(buttonCount = 4, perRow = novaHaloButtonsPerRow(272f)))
        assertTrue(
            novaHaloStageScrolls(compactHeight = false, fontScale = 1f, buttonRows = 2, wideLayout = false)
        )
    }

    @Test
    fun givenAShortPhoneInLandscape_thenTheStageScrollsAndATallTabletDoesNot() {
        assertTrue(
            novaHaloStageScrolls(compactHeight = true, fontScale = 1f, buttonRows = 1, wideLayout = false)
        )
        assertFalse(
            novaHaloStageScrolls(compactHeight = false, fontScale = 1f, buttonRows = 1, wideLayout = true)
        )
    }

    @Test
    fun givenLargeTextOnAPhone_thenTheStageScrollsButATabletStaysPut() {
        assertTrue(
            novaHaloStageScrolls(compactHeight = false, fontScale = 1.16f, buttonRows = 1, wideLayout = false)
        )
        assertFalse(
            novaHaloStageScrolls(compactHeight = false, fontScale = 1.15f, buttonRows = 1, wideLayout = false)
        )
        assertFalse(
            novaHaloStageScrolls(compactHeight = false, fontScale = 1.4f, buttonRows = 2, wideLayout = true)
        )
        assertTrue(
            novaHaloStageScrolls(compactHeight = true, fontScale = 1f, buttonRows = 1, wideLayout = true)
        )
    }

    @Test
    fun givenASpeakingTile_thenTalkBackHearsTheSpeakerAndAQuietTileStaysUnlabelled() {
        assertEquals("Active speaker", participantSpeakerState(isSpeaking = true, activeSpeakerLabel = "Active speaker"))
        assertNull(participantSpeakerState(isSpeaking = false, activeSpeakerLabel = "Active speaker"))
    }
}
