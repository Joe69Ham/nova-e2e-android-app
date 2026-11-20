/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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
package com.wire.android.util.permission

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MicrophonePermissionPolicyTest {

    @Test
    fun `asks once after login when the microphone is still missing`() {
        assertEquals(
            MicrophonePromptDecision.Ask,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Undecided,
            )
        )
    }

    @Test
    fun `asks on the next start for an already logged-in user when nothing was stored`() {
        assertEquals(
            MicrophonePromptDecision.Ask,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Undecided,
            )
        )
    }

    @Test
    fun `does not ask before login`() {
        assertEquals(
            MicrophonePromptDecision.SkipNotLoggedIn,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = false,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Undecided,
            )
        )
    }

    @Test
    fun `does not ask when the microphone is already granted`() {
        assertEquals(
            MicrophonePromptDecision.SkipAlreadyGranted,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = true,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Undecided,
            )
        )
    }

    @Test
    fun `does not ask again after a permanent denial`() {
        assertEquals(
            MicrophonePromptDecision.SkipPermanentlyDenied,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = true,
                storedResult = MicrophoneStoredResult.Undecided,
            )
        )
    }

    @Test
    fun `does not ask again after the user denied`() {
        assertEquals(
            MicrophonePromptDecision.SkipAlreadyDenied,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Denied,
            )
        )
    }

    @Test
    fun `legacy completed without a granted or denied result asks again`() {
        assertEquals(MicrophoneStoredResult.Undecided, MicrophoneStoredResult.fromStored(null))
        assertEquals(MicrophoneStoredResult.Undecided, MicrophoneStoredResult.fromStored("completed"))
        assertEquals(
            MicrophonePromptDecision.Ask,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.fromStored(null),
            )
        )
    }

    @Test
    fun `legacy completed with a permanent denial does not ask`() {
        assertEquals(
            MicrophonePromptDecision.SkipPermanentlyDenied,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = true,
                storedResult = MicrophoneStoredResult.fromStored(null),
            )
        )
    }

    @Test
    fun `asks again when a granted permission was reset and is missing`() {
        assertEquals(
            MicrophonePromptDecision.Ask,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Granted,
            )
        )
    }

    @Test
    fun `does not ask when a stored grant still has the permission`() {
        assertEquals(
            MicrophonePromptDecision.SkipAlreadyGranted,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = true,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Granted,
            )
        )
    }

    @Test
    fun `granted permission wins over a stored permanent denial`() {
        assertEquals(
            MicrophonePromptDecision.SkipAlreadyGranted,
            MicrophonePermissionPolicy.proactivePrompt(
                isLoggedIn = true,
                hasPermission = true,
                permanentlyDenied = true,
                storedResult = MicrophoneStoredResult.Denied,
            )
        )
    }

    @Test
    fun `stored result round trip keeps granted and denied`() {
        assertEquals("granted", MicrophoneStoredResult.Granted.toStored())
        assertEquals("denied", MicrophoneStoredResult.Denied.toStored())
        assertEquals(null, MicrophoneStoredResult.Undecided.toStored())
        assertEquals(MicrophoneStoredResult.Granted, MicrophoneStoredResult.fromStored("granted"))
        assertEquals(MicrophoneStoredResult.Denied, MicrophoneStoredResult.fromStored("denied"))
    }

    @Test
    fun `accept on the lock screen without permission asks to unlock first`() {
        assertEquals(
            LockScreenAcceptDecision.UnlockThenAsk,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = true,
                hasPermission = false,
                permanentlyDenied = false,
            )
        )
    }

    @Test
    fun `accept on the lock screen with permission continues`() {
        assertEquals(
            LockScreenAcceptDecision.Continue,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = true,
                hasPermission = true,
                permanentlyDenied = false,
            )
        )
    }

    @Test
    fun `accept while unlocked and missing permission uses the normal request`() {
        assertEquals(
            LockScreenAcceptDecision.Continue,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = false,
                hasPermission = false,
                permanentlyDenied = false,
            )
        )
    }

    @Test
    fun `accept without permission after a permanent denial shows the settings hint`() {
        assertEquals(
            LockScreenAcceptDecision.ShowPermanentDenial,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = true,
                hasPermission = false,
                permanentlyDenied = true,
            )
        )
        assertEquals(
            LockScreenAcceptDecision.ShowPermanentDenial,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = false,
                hasPermission = false,
                permanentlyDenied = true,
            )
        )
    }

    @Test
    fun `accept after a stored denial shows the settings hint on the lock screen and when unlocked`() {
        assertEquals(
            LockScreenAcceptDecision.ShowPermanentDenial,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Denied,
            )
        )
        assertEquals(
            LockScreenAcceptDecision.ShowPermanentDenial,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = false,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Denied,
            )
        )
    }

    @Test
    fun `accept after a reset permission still asks instead of opening settings`() {
        assertEquals(
            LockScreenAcceptDecision.UnlockThenAsk,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = true,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Granted,
            )
        )
        assertEquals(
            LockScreenAcceptDecision.Continue,
            MicrophonePermissionPolicy.lockScreenAccept(
                isKeyguardLocked = false,
                hasPermission = false,
                permanentlyDenied = false,
                storedResult = MicrophoneStoredResult.Granted,
            )
        )
    }
}
