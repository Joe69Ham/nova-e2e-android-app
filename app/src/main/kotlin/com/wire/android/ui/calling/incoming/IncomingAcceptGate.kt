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

/**
 * One accept attempt of one incoming call.
 * Audio/video choice and the permission callbacks belong to this attempt.
 * Cancelling, declining, or starting another attempt drops the previous callbacks.
 */
internal class IncomingAcceptGate {
    var attemptId: Long = 0
        private set
    var open: Boolean = false
        private set
    var answerType: AnswerCallType? = null
    var videoPending: Boolean = false
    private val permissionLaunches = ArrayDeque<Long>()

    fun begin(): Long {
        attemptId += 1
        open = true
        answerType = null
        videoPending = false
        permissionLaunches.clear()
        return attemptId
    }

    fun discard() {
        open = false
        answerType = null
        videoPending = false
        permissionLaunches.clear()
    }

    fun isCurrent(id: Long): Boolean = open && id == attemptId

    fun notePermissionLaunch() {
        if (open) permissionLaunches.addLast(attemptId)
    }

    /** The result answers only the attempt that launched that permission request. */
    fun takePermissionAttempt(): Long? {
        val id = permissionLaunches.removeFirstOrNull() ?: return null
        if (!open || id != attemptId) return null
        return id
    }
}
