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
package com.wire.android.ui.calling.incoming

import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IncomingVideoAcceptTest {

    @Test
    fun `Nur Audio answers as audio`() {
        assertEquals(AnswerCallType.AUDIO, ringingButtonAnswerType(withVideo = false))
    }

    @Test
    fun `Mit Video answers as video`() {
        assertEquals(AnswerCallType.VIDEO, ringingButtonAnswerType(withVideo = true))
    }

    @Test
    fun `Mit Video with the camera already allowed does not ask before accept`() {
        assertEquals(
            IncomingVideoAcceptStep.AnswerVideo,
            incomingVideoAcceptStep(cameraGranted = true, keyguardLocked = true),
        )
        assertEquals(
            IncomingVideoAcceptStep.AnswerVideo,
            incomingVideoAcceptStep(cameraGranted = true, keyguardLocked = false),
        )
    }

    @Test
    fun `Mit Video without the camera unlocks before the camera dialog`() {
        assertEquals(
            IncomingVideoAcceptStep.UnlockBeforeCameraDialog,
            incomingVideoAcceptStep(cameraGranted = false, keyguardLocked = true),
        )
    }

    @Test
    fun `Mit Video without the camera asks only after the lock screen is clear`() {
        assertEquals(
            IncomingVideoAcceptStep.AskCamera,
            incomingVideoAcceptStep(cameraGranted = false, keyguardLocked = false),
        )
    }

    @Test
    fun `a denied camera still answers, as audio`() {
        assertEquals(AnswerCallType.AUDIO, answerTypeForCameraPrompt(granted = false))
        assertEquals(AnswerCallType.VIDEO, answerTypeForCameraPrompt(granted = true))
    }
}
