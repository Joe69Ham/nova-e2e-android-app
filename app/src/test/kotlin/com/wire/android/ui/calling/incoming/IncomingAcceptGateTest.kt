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
    fun `a discarded attempt ignores a late permission result and the next attempt starts clean`() {
        val gate = IncomingAcceptGate()
        val first = gate.begin()
        gate.answerType = AnswerCallType.VIDEO
        gate.videoPending = true
        gate.notePermissionLaunch()

        gate.discard()

        assertFalse(gate.open)
        assertNull(gate.answerType)
        assertFalse(gate.videoPending)
        assertNull(gate.takePermissionAttempt())
        assertFalse(gate.isCurrent(first))
        gate.notePermissionLaunch()
        assertNull(gate.takePermissionAttempt())

        val next = gate.begin()
        assertTrue(next != first)
        assertNull(gate.answerType)
        assertFalse(gate.videoPending)
        gate.notePermissionLaunch()
        assertEquals(next, gate.takePermissionAttempt())
        assertNull(gate.takePermissionAttempt())
    }
}
