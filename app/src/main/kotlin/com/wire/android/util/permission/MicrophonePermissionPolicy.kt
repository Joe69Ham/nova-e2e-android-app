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
 * When to show the one-time microphone explanation.
 * Shown on the next start while logged in, not only right after a new login.
 */
enum class MicrophonePromptDecision {
    Ask,
    SkipNotLoggedIn,
    SkipAlreadyGranted,
    SkipPermanentlyDenied,
    SkipAlreadyDenied,
}

/**
 * Last answer stored for the microphone prompt.
 * A missing value, including a legacy "completed" flag with no granted/denied result, is [Undecided].
 */
enum class MicrophoneStoredResult {
    Undecided,
    Granted,
    Denied;

    fun toStored(): String? = when (this) {
        Undecided -> null
        Granted -> GRANTED
        Denied -> DENIED
    }

    companion object {
        const val GRANTED = "granted"
        const val DENIED = "denied"

        fun fromStored(value: String?): MicrophoneStoredResult = when (value) {
            GRANTED -> Granted
            DENIED -> Denied
            else -> Undecided
        }
    }
}

/**
 * What to do when a call is accepted and the microphone may still be missing.
 * A denial shows the settings hint. On the lock screen an undecided permission cannot
 * use the system dialog, so the user is asked to unlock first.
 */
enum class LockScreenAcceptDecision {
    Continue,
    UnlockThenAsk,
    ShowPermanentDenial,
}

object MicrophonePermissionPolicy {

    /**
     * Ask when the permission is missing and the last stored answer is not a denial.
     * [MicrophoneStoredResult.Undecided] covers a legacy "completed" flag: that flag is not a denial,
     * so the prompt is shown again unless [permanentlyDenied] is set.
     * A stored [MicrophoneStoredResult.Granted] whose permission was reset asks once more.
     */
    fun proactivePrompt(
        isLoggedIn: Boolean,
        hasPermission: Boolean,
        permanentlyDenied: Boolean,
        storedResult: MicrophoneStoredResult,
    ): MicrophonePromptDecision = when {
        !isLoggedIn -> MicrophonePromptDecision.SkipNotLoggedIn
        hasPermission -> MicrophonePromptDecision.SkipAlreadyGranted
        permanentlyDenied -> MicrophonePromptDecision.SkipPermanentlyDenied
        storedResult == MicrophoneStoredResult.Denied -> MicrophonePromptDecision.SkipAlreadyDenied
        else -> MicrophonePromptDecision.Ask
    }

    fun lockScreenAccept(
        isKeyguardLocked: Boolean,
        hasPermission: Boolean,
        permanentlyDenied: Boolean,
        storedResult: MicrophoneStoredResult = MicrophoneStoredResult.Undecided,
    ): LockScreenAcceptDecision = when {
        hasPermission -> LockScreenAcceptDecision.Continue
        permanentlyDenied || storedResult == MicrophoneStoredResult.Denied ->
            LockScreenAcceptDecision.ShowPermanentDenial
        isKeyguardLocked -> LockScreenAcceptDecision.UnlockThenAsk
        else -> LockScreenAcceptDecision.Continue
    }
}
