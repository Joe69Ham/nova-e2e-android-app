/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.android.ui.calling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId

/**
 * Nova foreground ringing: the automatic origin of one call activity. Once the activity was opened by the automatic
 * path, the origin stays for the whole lifetime of that activity (ringing, end screen, ringing again) until it
 * finishes or the user explicitly starts another route in it (a call request that is not this ringing screen, e.g.
 * a tap on another call or an outgoing call). While it stays:
 * - the window is capture-protected whatever the screenshot setting ([captureProtected]),
 * - no account is switched and the account is watched ([watchedAccount]),
 * - the window never shows over, wakes or dismisses the lock screen ([lockScreenFlagsAllowed]),
 * - Nova app lock or device lock on resume close it ([mustCloseOnResume]).
 * Answering opens the ongoing call activity, a different activity with normal rules.
 */
class NovaAutoRingSession {

    var origin: NovaAutoRing? by mutableStateOf(null)
        private set

    /** The drawn ringing content of the checked attempt was confirmed once. */
    private var drawnConfirmed = false

    /** The activity became an automatic one (accepted automatic intent, or restored after recreation). */
    fun begin(auto: NovaAutoRing) {
        origin = auto
        drawnConfirmed = false
    }

    /** The check right before showing passed for exactly [auto]. */
    fun markVerified(auto: NovaAutoRing) {
        if (origin == auto) origin = auto.copy(verified = true)
    }

    /**
     * A new call request reached the activity without the automatic path. Only the user starts such a route; if it is
     * not this ringing screen, normal rules apply from now on. Returns whether the origin ended.
     */
    fun onUserRequest(request: CallActivityRequest): Boolean {
        val current = origin ?: return false
        if (current.matches(request)) return false
        origin = null
        return true
    }

    /** Whether [request] shows the automatic ringing screen (still or again). */
    fun shows(request: CallActivityRequest): Boolean = origin?.matches(request) == true

    /** Nothing of the call may be composed yet: the check right before showing has not passed. */
    fun isWaitingForCheck(request: CallActivityRequest): Boolean = origin?.let { it.matches(request) && !it.verified } == true

    fun captureProtected(screenshotSettingEnabled: Boolean?): Boolean =
        novaCaptureProtected(origin != null, screenshotSettingEnabled)

    /** The account the automatic activity belongs to once shown; it closes when the current account is another. */
    fun watchedAccount(): UserId? = origin?.takeIf { it.verified }?.userId

    /** Show-when-locked / turn-screen-on are allowed only for an incoming call that was not opened automatically. */
    fun lockScreenFlagsAllowed(isIncomingCall: Boolean): Boolean = isIncomingCall && origin == null

    fun mustCloseOnResume(isAppLocked: Boolean, isDeviceLocked: Boolean): Boolean =
        origin != null && (isAppLocked || isDeviceLocked)

    /**
     * Ringing content of [conversationId] for Kalium attempt [drawnAttemptId] was drawn. Returns the checked origin to
     * confirm as shown, exactly once, and only if it is that attempt (a newer attempt is never confirmed for it).
     */
    fun confirmDrawn(conversationId: ConversationId, drawnAttemptId: String?): NovaAutoRing? {
        val current = origin ?: return null
        val confirm = !drawnConfirmed && current.verified && current.conversationId == conversationId &&
                drawnAttemptId != null && (current.attemptId == null || current.attemptId == drawnAttemptId)
        if (!confirm) return null
        drawnConfirmed = true
        return current.copy(attemptId = drawnAttemptId)
    }
}

/**
 * Nova foreground ringing: the content of an automatic activity is released only while it is resumed with window
 * focus, the check right before showing passed, and (for a fresh start) its reservation is still valid.
 */
internal fun novaAutoReleaseAllowed(inFrontWithFocus: Boolean, checkPassed: Boolean, reservationValid: Boolean): Boolean =
    inFrontWithFocus && checkPassed && reservationValid
