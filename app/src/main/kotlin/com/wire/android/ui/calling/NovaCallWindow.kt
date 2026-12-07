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

import android.os.Build
import android.view.WindowManager

/**
 * The call window flags as one value, derived only from what the call activity currently shows. Applied in one
 * place ([applyNovaCallWindowFlags]) for both the Android 8.0 flag path and the Android 8.1+ API.
 */
data class NovaCallWindowFlags(
    val keepScreenOn: Boolean,
    val showWhenLocked: Boolean,
    val turnScreenOn: Boolean,
    /** Android 8.0 only: incoming calls dismiss the keyguard together with FLAG_SHOW_WHEN_LOCKED. */
    val dismissKeyguard: Boolean,
)

/**
 * The flags for the current content: a call (ringing or active) keeps them as before (show over the lock screen
 * only for an incoming call); an end screen clears all of them, so it never shows over or wakes the lock screen.
 * Nova foreground ringing: an activity opened automatically ([autoRinging]) never shows over, wakes or dismisses the
 * lock screen, for its whole lifetime.
 */
fun novaCallWindowFlags(endScreenShown: Boolean, incomingCall: Boolean, autoRinging: Boolean = false): NovaCallWindowFlags =
    if (endScreenShown) {
        NovaCallWindowFlags(keepScreenOn = false, showWhenLocked = false, turnScreenOn = false, dismissKeyguard = false)
    } else if (autoRinging) {
        NovaCallWindowFlags(keepScreenOn = true, showWhenLocked = false, turnScreenOn = false, dismissKeyguard = false)
    } else {
        NovaCallWindowFlags(keepScreenOn = true, showWhenLocked = incomingCall, turnScreenOn = true, dismissKeyguard = incomingCall)
    }

/** What [applyNovaCallWindowFlags] needs from the activity; a fake in tests. */
interface NovaCallWindowOps {
    fun setWindowFlag(flag: Int, on: Boolean)
    fun setShowWhenLocked(on: Boolean)
    fun setTurnScreenOn(on: Boolean)
}

/** Writes [flags]: Android 8.1+ through setShowWhenLocked/setTurnScreenOn, Android 8.0 through window flags. */
@Suppress("DEPRECATION")
fun applyNovaCallWindowFlags(flags: NovaCallWindowFlags, sdkInt: Int, ops: NovaCallWindowOps) {
    ops.setWindowFlag(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, flags.keepScreenOn)
    if (sdkInt >= Build.VERSION_CODES.O_MR1) {
        ops.setShowWhenLocked(flags.showWhenLocked)
        ops.setTurnScreenOn(flags.turnScreenOn)
        // Never set on this path; cleared so nothing from an older state stays.
        ops.setWindowFlag(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD, false)
    } else {
        ops.setWindowFlag(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON, flags.turnScreenOn)
        ops.setWindowFlag(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED, flags.showWhenLocked)
        ops.setWindowFlag(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD, flags.dismissKeyguard)
    }
}

/**
 * Which end screen is the current content of the activity. Only the active end screen registers itself; a host
 * that is leaving (animated switch, old attempt) can only remove its own registration, never another one's,
 * so it can never bring the call flags back for a newer end screen.
 */
class NovaEndScreenRegistry {
    private var owner: Any? = null

    val isShown: Boolean get() = owner != null

    /** [newOwner] is now the current end screen. Returns whether the shown state changed. */
    fun show(newOwner: Any): Boolean {
        val changed = owner == null
        owner = newOwner
        return changed
    }

    /** [oldOwner] left. Only its own registration is removed. Returns whether the shown state changed. */
    fun hide(oldOwner: Any): Boolean {
        if (owner !== oldOwner) return false
        owner = null
        return true
    }
}

/**
 * The one place that writes the call window flags of a call activity for the Nova end screen.
 * - The current end screen registers ([onEndScreenShown]): the flags are cleared at once.
 * - An end screen leaving ([onEndScreenGone]) never writes anything: its last frame may still be on the display.
 * - Only when call content has drawn at least one frame ([onCallContentDrawn]) and no end screen is current are the
 *   call flags derived again from the current request ([isIncomingCall]); not while the activity is finishing.
 * Until then the window keeps no lock-screen flags; a new incoming call still rings through its notification.
 */
class NovaCallWindowController(
    private val ops: NovaCallWindowOps,
    private val sdkInt: Int,
    private val isIncomingCall: () -> Boolean,
    private val isFinishing: () -> Boolean,
    private val isAutoRinging: () -> Boolean = { false },
) {
    private val endScreens = NovaEndScreenRegistry()

    /** The flags were cleared for an end screen and not yet given back to call content. */
    private var released = false

    val endScreenShown: Boolean get() = endScreens.isShown

    fun onEndScreenShown(owner: Any) {
        endScreens.show(owner)
        released = true
        apply()
    }

    fun onEndScreenGone(owner: Any) {
        endScreens.hide(owner)
    }

    fun onCallContentDrawn() {
        if (released && !endScreens.isShown && !isFinishing()) {
            released = false
            apply()
        }
    }

    private fun apply() {
        applyNovaCallWindowFlags(novaCallWindowFlags(endScreens.isShown, isIncomingCall(), isAutoRinging()), sdkInt, ops)
    }

    /** Nova foreground ringing: writes the current flags now (the activity became an automatic one). */
    fun applyNow() = apply()
}
