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
package com.wire.android.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.wire.android.R
import com.wire.android.WireApplication
import com.wire.android.datastore.GlobalDataStore
import com.wire.android.ui.common.WireDialog
import com.wire.android.ui.common.WireDialogButtonProperties
import com.wire.android.ui.common.WireDialogButtonType
import com.wire.android.util.permission.MicrophonePermissionPolicy
import com.wire.android.util.permission.MicrophonePromptDecision
import com.wire.android.util.permission.MicrophoneStoredResult
import com.wire.android.util.permission.rememberRecordAudioPermissionFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun Context.microphonePromptStore(): GlobalDataStore? {
    val app = applicationContext as? WireApplication ?: return null
    // lateinit in WireApplication; isInitialized is not accessible from here
    return runCatching { app.globalDataStore.value }.getOrNull()
}

/**
 * On the next start while logged in, ask once when the microphone is still undecided.
 * Home is only composed for a logged-in session. A stored denial is not asked again.
 * A legacy "completed" flag without a granted/denied result counts as undecided.
 */
@Composable
fun MicrophonePermissionPrompt() {
    val context = LocalContext.current
    val store = remember(context) { context.microphonePromptStore() } ?: return
    val scope = rememberCoroutineScope()
    var showExplanation by rememberSaveable { mutableStateOf(false) }

    fun persist(result: MicrophoneStoredResult, permanentlyDenied: Boolean? = null) {
        scope.launch {
            store.setMicrophonePromptResult(result)
            if (permanentlyDenied != null) {
                store.setMicrophonePromptPermanentlyDenied(permanentlyDenied)
            }
        }
    }

    val permissionFlow = rememberRecordAudioPermissionFlow(
        onPermissionGranted = { persist(MicrophoneStoredResult.Granted, permanentlyDenied = false) },
        onPermissionDenied = { persist(MicrophoneStoredResult.Denied) },
        onPermissionPermanentlyDenied = {
            persist(MicrophoneStoredResult.Denied, permanentlyDenied = true)
        },
    )

    LaunchedEffect(store) {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val storedResult = store.microphonePromptResult().first()
        val permanentlyDenied = store.isMicrophonePromptPermanentlyDenied().first()
        if (hasPermission && (storedResult != MicrophoneStoredResult.Granted || permanentlyDenied)) {
            store.setMicrophonePromptResult(MicrophoneStoredResult.Granted)
            store.setMicrophonePromptPermanentlyDenied(false)
        }
        val decision = MicrophonePermissionPolicy.proactivePrompt(
            isLoggedIn = true,
            hasPermission = hasPermission,
            permanentlyDenied = permanentlyDenied,
            storedResult = storedResult,
        )
        if (decision == MicrophonePromptDecision.Ask) {
            showExplanation = true
        }
    }

    if (!showExplanation) return

    WireDialog(
        title = stringResource(R.string.microphone_permission_prompt_title),
        text = stringResource(R.string.microphone_permission_prompt_message),
        onDismiss = {
            showExplanation = false
            persist(MicrophoneStoredResult.Denied)
        },
        optionButton1Properties = WireDialogButtonProperties(
            text = stringResource(R.string.microphone_permission_prompt_allow),
            onClick = {
                showExplanation = false
                permissionFlow.launch()
            },
            type = WireDialogButtonType.Primary,
        ),
        dismissButtonProperties = WireDialogButtonProperties(
            text = stringResource(R.string.microphone_permission_prompt_not_now),
            onClick = {
                showExplanation = false
                persist(MicrophoneStoredResult.Denied)
            },
        ),
    )
}
