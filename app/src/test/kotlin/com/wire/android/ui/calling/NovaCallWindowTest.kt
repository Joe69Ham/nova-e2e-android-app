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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class NovaCallWindowTest {

    /** Records the effective window state like a real window would keep it. */
    private class FakeWindow : NovaCallWindowOps {
        val flags = mutableSetOf<Int>()
        var showWhenLockedValue = false
        var turnScreenOnValue = false

        override fun setWindowFlag(flag: Int, on: Boolean) {
            if (on) flags += flag else flags -= flag
        }

        override fun setShowWhenLocked(on: Boolean) {
            showWhenLockedValue = on
        }

        override fun setTurnScreenOn(on: Boolean) {
            turnScreenOnValue = on
        }

        /** Anything that could show this window over the keyguard or wake the screen. */
        @Suppress("DEPRECATION")
        fun exposesLockScreen(sdkInt: Int): Boolean {
            val legacy = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED in flags ||
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON in flags
            val modern = showWhenLockedValue || turnScreenOnValue
            return WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON in flags ||
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD in flags ||
                if (sdkInt >= Build.VERSION_CODES.O_MR1) modern else legacy
        }
    }

    @Test
    fun `an end screen clears every call flag, a call keeps them as before`() {
        assertEquals(
            NovaCallWindowFlags(keepScreenOn = false, showWhenLocked = false, turnScreenOn = false, dismissKeyguard = false),
            novaCallWindowFlags(endScreenShown = true, incomingCall = true),
        )
        assertEquals(
            NovaCallWindowFlags(keepScreenOn = true, showWhenLocked = true, turnScreenOn = true, dismissKeyguard = true),
            novaCallWindowFlags(endScreenShown = false, incomingCall = true),
        )
        assertEquals(
            NovaCallWindowFlags(keepScreenOn = true, showWhenLocked = false, turnScreenOn = true, dismissKeyguard = false),
            novaCallWindowFlags(endScreenShown = false, incomingCall = false),
        )
    }

    @ParameterizedTest
    @ValueSource(ints = [Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1, Build.VERSION_CODES.TIRAMISU])
    fun `applying the end screen flags leaves nothing that exposes the lock screen`(sdkInt: Int) {
        val window = FakeWindow()
        applyNovaCallWindowFlags(novaCallWindowFlags(endScreenShown = false, incomingCall = true), sdkInt, window)
        assertTrue(window.exposesLockScreen(sdkInt))

        applyNovaCallWindowFlags(novaCallWindowFlags(endScreenShown = true, incomingCall = true), sdkInt, window)

        assertFalse(window.exposesLockScreen(sdkInt))
    }

    @ParameterizedTest
    @ValueSource(ints = [Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1])
    fun `outgoing end screen, then incoming, then the incoming ends during the switch - flags stay cleared`(sdkInt: Int) {
        val window = FakeWindow()
        var incoming = false
        val controller = NovaCallWindowController(window, sdkInt, isIncomingCall = { incoming }, isFinishing = { false })
        val outgoingEnd = Any()
        val incomingEnd = Any()

        controller.onEndScreenShown(outgoingEnd)
        assertFalse(window.exposesLockScreen(sdkInt))

        // A new incoming call replaces the request; the outgoing end screen leaves the composition.
        incoming = true
        controller.onEndScreenGone(outgoingEnd)
        assertFalse(window.exposesLockScreen(sdkInt), "the old end screen's frame may still be on the display")

        // The incoming call ends before its content has drawn: its end screen registers.
        controller.onEndScreenShown(incomingEnd)
        controller.onCallContentDrawn()
        assertFalse(window.exposesLockScreen(sdkInt))

        controller.onEndScreenGone(outgoingEnd)
        assertFalse(window.exposesLockScreen(sdkInt))
        assertTrue(controller.endScreenShown)
    }

    @ParameterizedTest
    @ValueSource(ints = [Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1])
    fun `the lock screen flags come back only after the new call content has drawn`(sdkInt: Int) {
        val window = FakeWindow()
        val controller = NovaCallWindowController(window, sdkInt, isIncomingCall = { true }, isFinishing = { false })
        val missed = Any()

        controller.onEndScreenShown(missed)
        // A new call replaces the end screen; the end screen leaves the composition.
        controller.onEndScreenGone(missed)
        assertFalse(window.exposesLockScreen(sdkInt))

        // The ringing content of the new call has drawn its frames.
        controller.onCallContentDrawn()
        assertTrue(window.exposesLockScreen(sdkInt))
        assertFalse(controller.endScreenShown)
    }

    @ParameterizedTest
    @ValueSource(ints = [Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1])
    fun `a new end screen registering before the old one leaves keeps the flags cleared`(sdkInt: Int) {
        val window = FakeWindow()
        val controller = NovaCallWindowController(window, sdkInt, isIncomingCall = { true }, isFinishing = { false })
        val old = Any()
        val new = Any()

        controller.onEndScreenShown(old)
        controller.onEndScreenShown(new)
        controller.onEndScreenGone(old)
        controller.onCallContentDrawn()

        assertFalse(window.exposesLockScreen(sdkInt))
    }

    @Test
    fun `a finishing activity does not restore the call flags`() {
        val window = FakeWindow()
        val sdkInt = Build.VERSION_CODES.O_MR1
        val controller = NovaCallWindowController(window, sdkInt, isIncomingCall = { true }, isFinishing = { true })
        val end = Any()

        controller.onEndScreenShown(end)
        controller.onEndScreenGone(end)
        controller.onCallContentDrawn()

        assertFalse(window.exposesLockScreen(sdkInt))
    }

    @Test
    fun `call content drawn without any end screen before changes nothing`() {
        val window = FakeWindow()
        val sdkInt = Build.VERSION_CODES.O_MR1
        val controller = NovaCallWindowController(window, sdkInt, isIncomingCall = { true }, isFinishing = { false })

        controller.onCallContentDrawn()

        // The activity's own onCreate setup stays untouched (nothing written).
        assertTrue(window.flags.isEmpty())
        assertFalse(window.showWhenLockedValue)
    }
}
