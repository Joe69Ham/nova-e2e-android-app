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
package com.wire.android.ui.calling.ongoing

import com.wire.android.ui.calling.ongoing.participantsview.participantSpeakerState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallingAccessibilityTest {

    @Test
    fun givenAParticipantIsSpeaking_thenTheTileExposesThatState() {
        assertEquals("Active speaker", participantSpeakerState(isSpeaking = true, activeSpeakerLabel = "Active speaker"))
        assertNull(participantSpeakerState(isSpeaking = false, activeSpeakerLabel = "Active speaker"))
    }

    @Test
    fun givenTheHandleIsCollapsed_whenTalkBackActivatesIt_thenTheSheetExpands() {
        var expanded = 0
        var collapsed = 0
        val actions = callingParticipantHandleActions(
            expanded = false,
            expandLabel = "Expand",
            collapseLabel = "Collapse",
            expand = { expanded += 1 },
            collapse = { collapsed += 1 },
        )

        assertEquals("Expand", actions.clickLabel)
        assertTrue(actions.onClick())
        assertEquals(1, expanded)
        assertEquals(0, collapsed)
        assertTrue(actions.custom.first { it.label == "Expand" }.perform())
        assertTrue(actions.custom.first { it.label == "Collapse" }.perform())
        assertEquals(2, expanded)
        assertEquals(1, collapsed)
    }

    @Test
    fun givenTheHandleIsExpanded_whenTalkBackActivatesIt_thenTheSheetCollapses() {
        var collapsed = 0
        val actions = callingParticipantHandleActions(
            expanded = true,
            expandLabel = "Expand",
            collapseLabel = "Collapse",
            expand = {},
            collapse = { collapsed += 1 },
        )

        assertEquals("Collapse", actions.clickLabel)
        assertTrue(actions.onClick())
        assertEquals(1, collapsed)
    }
}
