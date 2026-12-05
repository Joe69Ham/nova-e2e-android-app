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

import com.wire.android.util.permission.MicrophoneStoredResult
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    @Test
    fun `a camera wish on a ringing audio call answers as video while capture is still off`() {
        assertEquals(AnswerCallType.VIDEO, novaHaloStandardAnswerType(isCameraOn = false, cameraRequested = true))
        assertEquals(AnswerCallType.VIDEO, novaHaloStandardAnswerType(isCameraOn = true, cameraRequested = false))
        assertEquals(null, novaHaloStandardAnswerType(isCameraOn = false, cameraRequested = false))
    }

    @Test
    fun `microphone already granted on the lock screen unlocks for the camera and does not store a microphone denial`() {
        val action = lockedAcceptAction(
            videoPending = true,
            microphoneGranted = true,
            microphonePermanentlyDenied = false,
            microphoneStored = MicrophoneStoredResult.Granted,
            cameraGranted = false,
            keyguardLocked = true,
        )
        assertEquals(LockedAcceptAction.UnlockForCamera, action)
        assertFalse(storesMicrophoneDenial(action))
        assertFalse(failedCameraUnlockAcceptsCall())
    }

    @Test
    fun `a missing microphone on the lock screen still uses the microphone dialog`() {
        val action = lockedAcceptAction(
            videoPending = true,
            microphoneGranted = false,
            microphonePermanentlyDenied = false,
            microphoneStored = MicrophoneStoredResult.Undecided,
            cameraGranted = false,
            keyguardLocked = true,
        )
        assertEquals(LockedAcceptAction.MicrophoneDialog, action)
        assertEquals(true, storesMicrophoneDenial(action))
    }

    @Test
    fun `the ringing camera button unlocks before asking when the camera is missing and the device is locked`() {
        assertEquals(RingingCameraGate.UnlockThenAsk, ringingCameraGate(cameraGranted = false, keyguardLocked = true))
        assertEquals(RingingCameraGate.ToggleNow, ringingCameraGate(cameraGranted = true, keyguardLocked = true))
        assertEquals(RingingCameraGate.ToggleNow, ringingCameraGate(cameraGranted = false, keyguardLocked = false))
    }
}
