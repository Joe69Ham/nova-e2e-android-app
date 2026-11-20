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

package com.wire.android.ui.calling.controlbuttons

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.wire.android.R
import com.wire.android.ui.theme.wireDimensions

@Composable
fun CallOptionsControls(
    isMuted: Boolean,
    isCameraOn: Boolean,
    isSpeakerOn: Boolean,
    toggleSpeaker: () -> Unit,
    toggleMute: () -> Unit,
    toggleVideo: () -> Unit,
    modifier: Modifier = Modifier,
    shouldShowSpeakerButton: Boolean = true,
    onCameraPermissionPermanentlyDenied: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MaterialTheme.wireDimensions.spacing32x),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        MicrophoneButton(
            isMuted = isMuted,
            onMicrophoneButtonClicked = toggleMute,
            label = stringResource(id = R.string.calling_button_label_microphone).uppercase(),
        )
        CameraButton(
            isCameraOn = isCameraOn,
            onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
            onCameraButtonClicked = toggleVideo,
            label = stringResource(id = R.string.calling_button_label_camera).uppercase(),
        )
        if (shouldShowSpeakerButton) {
            SpeakerButton(
                isSpeakerOn = isSpeakerOn,
                onSpeakerButtonClicked = toggleSpeaker,
                label = stringResource(id = R.string.calling_button_label_speaker).uppercase(),
            )
        }
    }
}

@Preview
@Composable
fun PreviewCallOptionsControls() {
    CallOptionsControls(
        isMuted = true,
        isCameraOn = false,
        isSpeakerOn = false,
        toggleSpeaker = { },
        toggleMute = { },
        toggleVideo = { },
        onCameraPermissionPermanentlyDenied = {}
    )
}

@Preview
@Composable
fun PreviewCallOptionsControlsWithoutSpeaker() {
    CallOptionsControls(
        isMuted = true,
        isCameraOn = false,
        isSpeakerOn = false,
        toggleSpeaker = { },
        toggleMute = { },
        toggleVideo = { },
        shouldShowSpeakerButton = false,
        onCameraPermissionPermanentlyDenied = {}
    )
}
