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

import com.wire.android.util.permission.LockScreenAcceptDecision
import com.wire.android.util.permission.MicrophonePermissionPolicy
import com.wire.android.util.permission.MicrophoneStoredResult
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType

/** What “Mit Video” may do before the call is answered. The camera dialog is never first. */
internal enum class IncomingVideoAcceptStep {
    /** Camera is already allowed. Answer as video. Do not show a dialog. */
    AnswerVideo,

    /** The lock screen is up. Unlock before any camera dialog, same as the microphone rule. */
    UnlockBeforeCameraDialog,

    /** The lock screen is clear and beginAccept has started. The camera dialog may show. */
    AskCamera,
}

internal fun incomingVideoAcceptStep(
    cameraGranted: Boolean,
    keyguardLocked: Boolean,
): IncomingVideoAcceptStep = when {
    cameraGranted -> IncomingVideoAcceptStep.AnswerVideo
    keyguardLocked -> IncomingVideoAcceptStep.UnlockBeforeCameraDialog
    else -> IncomingVideoAcceptStep.AskCamera
}

/** “Nur Audio” answers AUDIO. “Mit Video” answers VIDEO. The local camera stays off until the call connects. */
internal fun ringingButtonAnswerType(withVideo: Boolean): AnswerCallType =
    if (withVideo) AnswerCallType.VIDEO else AnswerCallType.AUDIO

/**
 * The four-button accept has no explicit type.
 * A camera that is already on, or a wish stored while the call is still ringing, answers as video.
 */
internal fun novaHaloStandardAnswerType(isCameraOn: Boolean, cameraRequested: Boolean): AnswerCallType? =
    if (isCameraOn || cameraRequested) AnswerCallType.VIDEO else null

/**
 * A camera denial still answers. The call must not stay ringing.
 * Denial answers as audio. A grant answers as video.
 */
internal fun answerTypeForCameraPrompt(granted: Boolean): AnswerCallType =
    if (granted) AnswerCallType.VIDEO else AnswerCallType.AUDIO

/**
 * What “Mit Video” does on the lock screen.
 * Microphone already allowed and only the camera missing must not open the microphone dialog.
 */
internal enum class LockedAcceptAction {
    Continue,
    MicrophoneDialog,
    UnlockForCamera,
    PermanentDenial,
}

internal fun lockedAcceptAction(
    videoPending: Boolean,
    microphoneGranted: Boolean,
    microphonePermanentlyDenied: Boolean,
    microphoneStored: MicrophoneStoredResult,
    cameraGranted: Boolean,
    keyguardLocked: Boolean,
): LockedAcceptAction {
    if (videoPending && !cameraGranted && keyguardLocked && microphoneGranted) {
        return LockedAcceptAction.UnlockForCamera
    }
    val microphone = MicrophonePermissionPolicy.lockScreenAccept(
        isKeyguardLocked = keyguardLocked,
        hasPermission = microphoneGranted,
        permanentlyDenied = microphonePermanentlyDenied,
        storedResult = microphoneStored,
    )
    if (
        videoPending &&
        !cameraGranted &&
        keyguardLocked &&
        microphone != LockScreenAcceptDecision.ShowPermanentDenial
    ) {
        return LockedAcceptAction.MicrophoneDialog
    }
    return when (microphone) {
        LockScreenAcceptDecision.Continue -> LockedAcceptAction.Continue
        LockScreenAcceptDecision.UnlockThenAsk -> LockedAcceptAction.MicrophoneDialog
        LockScreenAcceptDecision.ShowPermanentDenial -> LockedAcceptAction.PermanentDenial
    }
}

/** “Not now” on the microphone dialog stores Denied. The camera unlock does not. */
internal fun storesMicrophoneDenial(action: LockedAcceptAction): Boolean =
    action == LockedAcceptAction.MicrophoneDialog

/** A failed unlock while the camera dialog is still waiting does not answer the call. */
internal fun failedCameraUnlockAcceptsCall(): Boolean = false

/** The ringing camera button uses the same keyguard rule as “Mit Video”. */
internal enum class RingingCameraGate {
    ToggleNow,
    UnlockThenAsk,
}

internal fun ringingCameraGate(cameraGranted: Boolean, keyguardLocked: Boolean): RingingCameraGate =
    if (!cameraGranted && keyguardLocked) RingingCameraGate.UnlockThenAsk else RingingCameraGate.ToggleNow
