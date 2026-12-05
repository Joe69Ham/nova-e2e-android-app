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

/** The choice on the ringing screen. The standard accept uses [AcceptAttempt.explicit] false. */
internal enum class AcceptMedia {
    AUDIO,
    VIDEO,
}

/** The system step this attempt is waiting for. There is at most one. */
internal enum class PendingPermission {
    NONE,
    MIC,
    CAMERA,
    UNLOCK,
}

/**
 * The one open accept attempt.
 * A new choice replaces it. A permission or unlock callback carries [callInstanceId] and [attemptId]
 * and is applied only when both still name this attempt and [pendingPermission].
 */
internal data class AcceptAttempt(
    val callInstanceId: String,
    val attemptId: Long,
    val media: AcceptMedia,
    val pendingPermission: PendingPermission = PendingPermission.NONE,
    /** False keeps the one-argument answer, so a camera wish stored before it runs still counts. */
    val explicit: Boolean = true,
    /** “Mit Video” still needs the camera dialog. The microphone dialog is not a substitute. */
    val awaitingCamera: Boolean = false,
)

internal enum class PermissionDelivery {
    Ignored,
    MicrophoneDenied,
    /** Camera was refused. The attempt continues as explicit audio, as before. */
    CameraDeniedAnswerAudio,
    ProceedToMicrophone,
    Unlocked,
    Accepted,
}

/** A callback applies only when both ids and the permission it was launched for are still current. */
internal fun permissionResultApplies(
    current: AcceptAttempt?,
    callInstanceId: String,
    attemptId: Long,
    permission: PendingPermission,
): Boolean = current != null &&
    current.callInstanceId == callInstanceId &&
    current.attemptId == attemptId &&
    current.pendingPermission == permission &&
    permission != PendingPermission.NONE

internal fun AcceptAttempt.answerType(): AnswerCallType? = when {
    media == AcceptMedia.VIDEO -> AnswerCallType.VIDEO
    explicit -> AnswerCallType.AUDIO
    else -> null
}
