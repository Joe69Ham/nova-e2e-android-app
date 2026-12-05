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
 * A camera denial still answers. The call must not stay ringing.
 * Denial answers as audio. A grant answers as video.
 */
internal fun answerTypeForCameraPrompt(granted: Boolean): AnswerCallType =
    if (granted) AnswerCallType.VIDEO else AnswerCallType.AUDIO
