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
package com.wire.android.ui.calling.common

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.android.resources.ScreenSize
import com.wire.android.ui.calling.incoming.IncomingCallContent
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.calling.ongoing.PreviewOngoingCallAudio
import com.wire.android.ui.calling.ongoing.PreviewOngoingGroupCall
import com.wire.android.ui.calling.ongoing.PreviewOngoingGroupCallOwnCamera
import com.wire.android.ui.calling.ongoing.PreviewOngoingOneToOneVideoCameraOn
import com.wire.android.ui.calling.ongoing.PreviewOngoingCallScreenConnecting
import com.wire.android.ui.calling.ongoing.PreviewOngoingOneToOneVideoCamerasOff
import com.wire.android.ui.calling.outgoing.OutgoingCallContent
import com.wire.android.ui.theme.WireTheme
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.id.ConversationId
import org.junit.Rule
import org.junit.Test

/**
 * Layout shots for the six call states at the four Design D sizes.
 * Density is 160 so a pixel is one dp. Inspection mode skips RenderEffect and the camera view.
 * The shots use the same content composables as the previews. The classification banner
 * still reads [LocalViewModelStoreOwner] before it takes the inspection stub, so the
 * snapshot provides an empty store and no Metro view model is created.
 * Reference images are not in the tree. Record them later with Joes OK.
 */
class NovaHaloPaparazziTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = phone(width = 360, height = 640),
    )

    @Test
    fun incomingAudio() = shoot("incoming-audio") {
        IncomingCallContent(
            callState = callState(cameraOn = false),
            toggleMute = {},
            toggleVideo = {},
            declineCall = {},
            acceptCall = {},
            onVideoPreviewCreated = {},
            onSelfClearVideoPreview = {},
            onCameraPermissionPermanentlyDenied = {},
            onMinimiseScreen = {},
        )
    }

    @Test
    fun incomingVideo() = shoot("incoming-video") {
        // 1:1 video keeps the baseline buttons: decline, microphone, camera, accept.
        IncomingCallContent(
            callState = callState(
                cameraOn = true,
                conversationType = ConversationTypeForCall.OneOnOne,
            ),
            toggleMute = {},
            toggleVideo = {},
            declineCall = {},
            acceptCall = {},
            onVideoPreviewCreated = {},
            onSelfClearVideoPreview = {},
            onCameraPermissionPermanentlyDenied = {},
            onMinimiseScreen = {},
        )
    }

    @Test
    fun outgoing() = shoot("outgoing") {
        OutgoingCallContent(
            callState = callState(cameraOn = false),
            toggleMute = {},
            toggleSpeaker = {},
            toggleVideo = {},
            onHangUpCall = {},
            onVideoPreviewCreated = {},
            onSelfClearVideoPreview = {},
            onCameraPermissionPermanentlyDenied = {},
            onMinimiseScreen = {},
        )
    }

    @Test
    fun outgoingVideo() = shoot("outgoing-video") {
        OutgoingCallContent(
            callState = callState(cameraOn = true),
            toggleMute = {},
            toggleSpeaker = {},
            toggleVideo = {},
            onHangUpCall = {},
            onVideoPreviewCreated = {},
            onSelfClearVideoPreview = {},
            onCameraPermissionPermanentlyDenied = {},
            onMinimiseScreen = {},
        )
    }

    @Test
    fun connecting() = shoot("connecting") {
        PreviewOngoingCallScreenConnecting()
    }

    @Test
    fun active() = shoot("active") {
        PreviewOngoingCallAudio()
    }

    @Test
    fun ongoingOneToOneVideoCamerasOff() = shoot("ongoing-video-cameras-off") {
        PreviewOngoingOneToOneVideoCamerasOff()
    }

    @Test
    fun ongoingGroup() = shoot("ongoing-group") {
        // Group bar in the Design D glass card: mic, speaker, camera, reactions, leave.
        PreviewOngoingGroupCall()
    }

    @Test
    fun ongoingGroupOwnCamera() = shoot("ongoing-group-own-camera") {
        // With the own camera on, "switch" sits between camera and leave.
        PreviewOngoingGroupCallOwnCamera()
    }

    @Test
    fun ongoingOneToOneVideoCameraOn() = shoot("ongoing-video-camera-on") {
        PreviewOngoingOneToOneVideoCameraOn()
    }

    private fun shoot(name: String, content: @Composable () -> Unit) {
        devices.forEach { (label, config) ->
            paparazzi.unsafeUpdateConfig(deviceConfig = config)
            paparazzi.snapshot(name = "$name-$label") {
                val owners = remember { SnapshotOwners() }
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalViewModelStoreOwner provides owners,
                    LocalLifecycleOwner provides owners,
                    LocalOnBackPressedDispatcherOwner provides owners,
                    LocalActivityResultRegistryOwner provides owners,
                ) {
                    WireTheme { content() }
                }
            }
        }
    }
}

private val devices = listOf(
    "small" to phone(width = 360, height = 640),
    "medium" to phone(width = 393, height = 852),
    "large" to phone(width = 440, height = 956),
    "tablet" to phone(width = 820, height = 1180, tablet = true),
    // Promo only (werbung branch): 1080 x 2400 px at xxhdpi = 360 x 800 dp, for a sharp video.
    "promo" to DeviceConfig(
        screenWidth = 1080,
        screenHeight = 2400,
        xdpi = 480,
        ydpi = 480,
        orientation = ScreenOrientation.PORTRAIT,
        density = Density.XXHIGH,
        size = ScreenSize.NORMAL,
    ),
)

private fun phone(width: Int, height: Int, tablet: Boolean = false): DeviceConfig = DeviceConfig(
    screenWidth = width,
    screenHeight = height,
    xdpi = 160,
    ydpi = 160,
    orientation = ScreenOrientation.PORTRAIT,
    density = Density.MEDIUM,
    size = if (tablet) ScreenSize.XLARGE else ScreenSize.NORMAL,
)

private fun callState(
    cameraOn: Boolean,
    conversationType: ConversationTypeForCall = ConversationTypeForCall.OneOnOne,
) = CallState(
    conversationId = ConversationId("value", "domain"),
    conversationName = ConversationName.Known("Sarah Miller"),
    isCameraOn = cameraOn,
    isMuted = false,
    conversationTypeForCall = conversationType,
)

/**
 * Paparazzi has no activity. The call screens register a back callback and a permission launcher
 * while they compose, so the snapshot supplies those owners. The classification banner also
 * requires a [ViewModelStoreOwner] before inspection mode can return its preview stub.
 * Inspection mode still skips the camera.
 */
private class SnapshotOwners :
    LifecycleOwner,
    OnBackPressedDispatcherOwner,
    ActivityResultRegistryOwner,
    ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)

    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = registry

    override val onBackPressedDispatcher = OnBackPressedDispatcher()

    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) = Unit
    }

    init {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }
}
