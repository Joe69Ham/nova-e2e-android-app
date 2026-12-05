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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IncomingAcceptGateTest {

    @Test
    fun `a permission result applies only when the call, the attempt and the permission still match`() {
        val video = AcceptAttempt(
            callInstanceId = "call-a",
            attemptId = 1L,
            media = AcceptMedia.VIDEO,
            pendingPermission = PendingPermission.CAMERA,
            explicit = true,
            awaitingCamera = true,
        )
        val audio = AcceptAttempt(
            callInstanceId = "call-a",
            attemptId = 2L,
            media = AcceptMedia.AUDIO,
            pendingPermission = PendingPermission.MIC,
            explicit = true,
        )

        assertTrue(permissionResultApplies(video, "call-a", 1L, PendingPermission.CAMERA))
        assertFalse(permissionResultApplies(audio, "call-a", 1L, PendingPermission.CAMERA))
        assertFalse(permissionResultApplies(audio, "call-a", 2L, PendingPermission.CAMERA))
        assertTrue(permissionResultApplies(audio, "call-a", 2L, PendingPermission.MIC))
        assertFalse(permissionResultApplies(null, "call-a", 2L, PendingPermission.MIC))
        assertFalse(permissionResultApplies(audio, "call-b", 2L, PendingPermission.MIC))
        assertFalse(permissionResultApplies(audio, "call-a", 2L, PendingPermission.NONE))

        assertEquals(AnswerCallType.VIDEO, video.answerType())
        assertEquals(AnswerCallType.AUDIO, audio.answerType())
        assertNull(
            AcceptAttempt(callInstanceId = "call-a", attemptId = 3L, media = AcceptMedia.AUDIO, explicit = false).answerType(),
        )
    }
}
