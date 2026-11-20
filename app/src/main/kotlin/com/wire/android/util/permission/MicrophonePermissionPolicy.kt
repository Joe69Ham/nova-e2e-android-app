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

/**
 * When to show the one-time microphone explanation after login.
 * A permanent denial is remembered so the prompt is not shown again.
 */
enum class MicrophonePromptDecision {
    Ask,
    SkipNotLoggedIn,
    SkipAlreadyGranted,
    SkipPermanentlyDenied,
    SkipAlreadyPrompted,
}

/**
 * What to do when a call is accepted and the microphone may still be missing.
 * On the lock screen the system dialog cannot be shown, so the user is asked to unlock first.
 */
enum class LockScreenAcceptDecision {
    Continue,
    UnlockThenAsk,
    ShowPermanentDenial,
}

object MicrophonePermissionPolicy {

    fun proactivePrompt(
        isLoggedIn: Boolean,
        hasPermission: Boolean,
        permanentlyDenied: Boolean,
        alreadyPrompted: Boolean,
    ): MicrophonePromptDecision = when {
        !isLoggedIn -> MicrophonePromptDecision.SkipNotLoggedIn
        hasPermission -> MicrophonePromptDecision.SkipAlreadyGranted
        permanentlyDenied -> MicrophonePromptDecision.SkipPermanentlyDenied
        alreadyPrompted -> MicrophonePromptDecision.SkipAlreadyPrompted
        else -> MicrophonePromptDecision.Ask
    }

    fun lockScreenAccept(
        isKeyguardLocked: Boolean,
        hasPermission: Boolean,
        permanentlyDenied: Boolean,
    ): LockScreenAcceptDecision = when {
        hasPermission -> LockScreenAcceptDecision.Continue
        permanentlyDenied -> LockScreenAcceptDecision.ShowPermanentDenial
        isKeyguardLocked -> LockScreenAcceptDecision.UnlockThenAsk
        else -> LockScreenAcceptDecision.Continue
    }
}
