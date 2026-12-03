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

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.MotionDurationScale
import com.wire.android.ui.calling.ongoing.callingParticipantHandleActions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallMotionTest {

    @Test
    fun givenAnimationsOff_whenTheHandleMovesTheSheet_thenThatChangeUsesZeroMotionScale() = runTest {
        val animated = fadeIn() togetherWith fadeOut()
        val still = callContentTransform(animationsEnabled = false, animated = animated)
        assertSame(EnterTransition.None, still.targetContentEnter)
        assertSame(ExitTransition.None, still.initialContentExit)
        assertFalse(showConnectingSpinner(false))
        assertTrue(showConnectingSpinner(true))

        var expanded = 0
        var collapsed = 0
        val actions = callingParticipantHandleActions(
            expanded = false,
            expandLabel = "Expand",
            collapseLabel = "Collapse",
            expand = { expanded += 1 },
            collapse = { collapsed += 1 },
        )
        assertTrue(actions.onClick())
        assertEquals(1, expanded)

        var scale = 1f
        runCallSheetChange(animationsEnabled = false) {
            // runTest's receiver hides the continuation, where the zero scale is installed.
            scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
            actions.custom.first { it.label == "Collapse" }.perform()
        }
        assertEquals(0f, scale)
        assertEquals(1, collapsed)

        var untouched = -1f
        runCallSheetChange(animationsEnabled = true) {
            untouched = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: -1f
        }
        assertEquals(-1f, untouched)
    }
}
