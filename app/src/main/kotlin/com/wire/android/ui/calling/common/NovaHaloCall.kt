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
@file:Suppress("TooManyFunctions")

package com.wire.android.ui.calling.common

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.model.ImageAsset
import com.wire.android.model.NameBasedAvatar
import com.wire.android.model.UserAvatarData
import com.wire.android.ui.common.avatar.UserProfileAvatar
import com.wire.android.ui.common.avatar.UserProfileAvatarType
import com.wire.android.util.permission.rememberCameraPermissionFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nova E2E call screen, variant D (Halo + Orbit). Drawing only: the screens pass the
 * same click actions the call screen already had.
 */
object NovaHalo {
    val Teal = Color(0xFF3FD0C9)
    val Blue = Color(0xFF3A7BFF)
    val Red = Color(0xFFF0545F)
    val Background = Color(0xFF0B0F14)
    val BackgroundMid = Color(0xFF111821)
    val CardFill = Color(0xCC12161C)
    val CardBorder = Color(0x33FFFFFF)
    val NeutralButton = Color(0xFF262A30)
    val NeutralBorder = Color(0x33FFFFFF)
    val TextPrimary = Color(0xFFF2F4F6)
    val TextSecondary = Color(0xFFB3BAC3)
    val AcceptGradient = Brush.linearGradient(listOf(Teal, Blue))
    val RingGradient = Brush.sweepGradient(listOf(Teal, Blue, Teal.copy(alpha = 0.25f), Teal))
    val AccentLine = Brush.horizontalGradient(listOf(Teal, Blue))

    const val PORTRAIT_FRACTION = 0.40f
    val ButtonMinSize = 48.dp
    val PortraitMaxWide = 420.dp
    const val RING_ROTATION_MS = 6000
    const val GLOW_BREATH_MS = 700 // out and back is 1.4 s
    const val DOT_RING_MS = 1200
    const val DOT_RING_COUNT = 3
    const val DOT_GLYPHS = " .·:+*"
}

enum class NovaHaloButtonStyle { Neutral, Active, Accept, Danger }

data class NovaHaloButton(
    @DrawableRes val icon: Int,
    val label: String,
    val contentDescription: String,
    val style: NovaHaloButtonStyle,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val stateDescription: String? = null,
)

enum class NovaHaloPhase { Ringing, Active, Dimmed }

@Composable
fun NovaHaloBackdrop(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(NovaHalo.Background, NovaHalo.BackgroundMid, NovaHalo.Background)
                )
            )
    )
}

@Composable
fun NovaHaloWordmark(modifier: Modifier = Modifier) {
    val wide = isCallWideLayout()
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painter = painterResource(id = R.drawable.nova_wortmarke),
            contentDescription = "Nova E²E",
            modifier = Modifier.size(
                width = if (wide) 230.dp else 170.dp,
                height = if (wide) 58.dp else 43.dp
            )
        )
        Text(
            text = "END-TO-END ENCRYPTED",
            color = NovaHalo.TextSecondary,
            fontSize = if (wide) 12.sp else 10.sp,
            letterSpacing = 3.sp,
            modifier = Modifier
                .padding(top = 4.dp)
                .clearAndSetSemantics { }
        )
    }
}

/** Portrait at 40% of the width (tablet max 420 dp), with ring, glow and ASCII rings while ringing. */
@Composable
fun NovaHaloPortrait(
    name: String,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    phase: NovaHaloPhase,
    modifier: Modifier = Modifier,
    showPictureInPreview: Boolean = false,
    maxSize: Dp = Dp.Unspecified,
) {
    val config = LocalConfiguration.current
    val wide = isCallWideLayout()
    var portrait = config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION
    if (wide) portrait = min(portrait, NovaHalo.PortraitMaxWide)
    if (maxSize != Dp.Unspecified) portrait = min(portrait, maxSize)
    val animate = phase == NovaHaloPhase.Ringing && rememberSystemAnimationsEnabled()
    val stage = portrait * 1.7f
    val dimAlpha = if (phase == NovaHaloPhase.Dimmed) 0.55f else 1f

    Box(contentAlignment = Alignment.Center, modifier = modifier.size(stage)) {
        if (animate) {
            NovaHaloAnimatedLayers(modifier = Modifier.fillMaxSize(), portrait = portrait)
        } else {
            NovaHaloStaticGlow(modifier = Modifier.fillMaxSize(), portrait = portrait, dimmed = phase == NovaHaloPhase.Dimmed)
        }
        val ringWidth = 3.dp
        if (animate) {
            NovaHaloRotatingRing(size = portrait + ringWidth * 6, width = ringWidth)
        } else {
            Canvas(modifier = Modifier.size(portrait + ringWidth * 6).alpha(dimAlpha)) {
                drawCircle(
                    brush = NovaHalo.RingGradient,
                    radius = size.minDimension / 2f - ringWidth.toPx() / 2f,
                    style = Stroke(width = ringWidth.toPx())
                )
            }
        }
        val painter = rememberCallAvatarPainter(avatarAsset, showPictureInPreview)
        val desaturate = if (phase == NovaHaloPhase.Dimmed) {
            ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.35f) })
        } else {
            null
        }
        if (painter != null) {
            Image(
                painter = painter,
                contentDescription = stringResource(com.wire.android.ui.common.R.string.content_description_user_avatar),
                contentScale = ContentScale.Crop,
                colorFilter = desaturate,
                modifier = Modifier
                    .size(portrait)
                    .clip(CircleShape)
                    .alpha(dimAlpha)
            )
        } else {
            Box(modifier = Modifier.alpha(dimAlpha)) {
                UserProfileAvatar(
                    avatarData = UserAvatarData(asset = null, nameBasedAvatar = NameBasedAvatar(name, accentId)),
                    size = portrait,
                    padding = 0.dp,
                    type = UserProfileAvatarType.WithoutIndicators,
                )
            }
        }
    }
}

@Composable
private fun NovaHaloStaticGlow(modifier: Modifier, portrait: Dp, dimmed: Boolean) {
    Canvas(modifier = modifier) {
        val r = portrait.toPx() / 2f
        drawCircle(
            brush = Brush.radialGradient(
                listOf(NovaHalo.Teal.copy(alpha = if (dimmed) 0.06f else 0.16f), Color.Transparent),
                center = center,
                radius = r * 1.6f
            ),
            radius = r * 1.6f
        )
    }
}

@Composable
private fun NovaHaloRotatingRing(size: Dp, width: Dp) {
    val transition = rememberInfiniteTransition(label = "halo-ring")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(NovaHalo.RING_ROTATION_MS, easing = LinearEasing)),
        label = "halo-ring-angle"
    )
    Canvas(modifier = Modifier.size(size).rotate(angle)) {
        drawCircle(
            brush = NovaHalo.RingGradient,
            radius = this.size.minDimension / 2f - width.toPx() / 2f,
            style = Stroke(width = width.toPx())
        )
    }
}

/** Breathing glow (±6%, 1.4 s) and three offset ASCII rings (1.2 s each, fainter outward). */
@Composable
private fun NovaHaloAnimatedLayers(modifier: Modifier, portrait: Dp) {
    val transition = rememberInfiniteTransition(label = "halo")
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(NovaHalo.GLOW_BREATH_MS), RepeatMode.Reverse),
        label = "halo-breath"
    )
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(NovaHalo.DOT_RING_MS, easing = LinearEasing)),
        label = "halo-dots"
    )
    val measurer = rememberTextMeasurer()
    val glyphStyle = remember { TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
    val glyphs = remember(measurer) {
        NovaHalo.DOT_GLYPHS.map { measurer.measure(it.toString(), glyphStyle) }
    }
    Canvas(modifier = modifier) {
        val r = portrait.toPx() / 2f
        val glow = r * (1.5f + 0.09f * breath)
        drawCircle(
            brush = Brush.radialGradient(
                listOf(NovaHalo.Teal.copy(alpha = 0.10f + 0.10f * breath), Color.Transparent),
                center = center,
                radius = glow
            ),
            radius = glow
        )
        val maxOut = size.minDimension / 2f
        repeat(NovaHalo.DOT_RING_COUNT) { ring ->
            val phase = (progress + ring.toFloat() / NovaHalo.DOT_RING_COUNT) % 1f
            val radius = r * 1.08f + (maxOut - r * 1.08f) * phase
            val alpha = (1f - phase) * 0.85f
            val count = (2 * PI * radius / 18.dp.toPx()).toInt().coerceAtLeast(12)
            for (i in 0 until count) {
                val a = (2 * PI * i / count) + ring * 0.21
                val glyphIndex = ((i * 7 + ring * 3) % glyphs.size).let { if (phase > 0.55f) it % 2 else it }
                val layout = glyphs[glyphIndex]
                val x = center.x + (radius * cos(a)).toFloat() - layout.size.width / 2f
                val y = center.y + (radius * sin(a)).toFloat() - layout.size.height / 2f
                drawText(layout, color = NovaHalo.Teal.copy(alpha = alpha), topLeft = Offset(x, y))
            }
        }
    }
}

@Composable
fun NovaHaloTitle(
    name: String,
    status: String?,
    modifier: Modifier = Modifier,
    statusColor: Color = NovaHalo.TextSecondary,
    liveDot: Boolean = false,
    nameTrailing: @Composable RowScope.() -> Unit = {},
) {
    val wide = isCallWideLayout()
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                color = NovaHalo.TextPrimary,
                fontSize = if (wide) 40.sp else 30.sp,
                lineHeight = if (wide) 46.sp else 36.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            nameTrailing()
        }
        Box(
            modifier = Modifier
                .padding(top = 10.dp)
                .size(width = 56.dp, height = 3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(NovaHalo.AccentLine)
        )
        if (!status.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 12.dp)
            ) {
                if (liveDot) {
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(NovaHalo.Teal)
                    )
                }
                Text(
                    text = status,
                    color = statusColor,
                    fontSize = if (wide) 19.sp else 16.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Glass card: the end-to-end line, then round buttons on one line (wrapping on a narrow phone). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NovaHaloControlCard(
    buttons: List<NovaHaloButton>,
    modifier: Modifier = Modifier,
    showEncryptionLine: Boolean = true,
) {
    val wide = isCallWideLayout()
    val five = buttons.size >= 5
    val buttonSize = when {
        wide && five -> 76.dp
        wide -> 84.dp
        five -> 64.dp
        else -> 72.dp
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .widthIn(max = if (wide) 640.dp else Dp.Unspecified)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(NovaHalo.CardFill)
            .border(1.dp, NovaHalo.CardBorder, RoundedCornerShape(28.dp))
            .padding(top = 16.dp, bottom = 18.dp, start = 8.dp, end = 8.dp)
    ) {
        if (showEncryptionLine) {
            NovaHaloEncryptionLine()
            Spacer(modifier = Modifier.height(14.dp))
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val perRow = novaHaloButtonsPerRow(maxWidth.value)
            val rows = novaHaloButtonRowCount(buttons.size, perRow)
            val size = if (rows <= 1) {
                val fitting = (maxWidth / buttons.size.coerceAtLeast(1)) - 8.dp
                min(buttonSize, fitting).coerceAtLeast(NovaHalo.ButtonMinSize)
            } else {
                val slot = maxWidth / perRow.coerceAtLeast(1)
                min(buttonSize, slot - 4.dp).coerceAtLeast(NovaHalo.ButtonMinSize)
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                maxItemsInEachRow = perRow,
            ) {
                buttons.forEach { NovaHaloRoundButton(it, size) }
            }
        }
    }
}

@Composable
fun NovaHaloEncryptionLine(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.calling_halo_end_to_end_encrypted)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Icon(
            painter = painterResource(id = com.wire.android.ui.common.R.drawable.ic_lock),
            contentDescription = null,
            tint = NovaHalo.TextSecondary,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            color = NovaHalo.TextSecondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
private fun NovaHaloRoundButton(button: NovaHaloButton, size: Dp) {
    val (fill, iconTint) = when (button.style) {
        NovaHaloButtonStyle.Neutral -> Pair<Any, Color>(NovaHalo.NeutralButton, NovaHalo.TextPrimary)
        NovaHaloButtonStyle.Active -> Pair<Any, Color>(NovaHalo.TextPrimary, Color(0xFF14181E))
        NovaHaloButtonStyle.Accept -> Pair<Any, Color>(NovaHalo.AcceptGradient, Color(0xFF0B1A24))
        NovaHaloButtonStyle.Danger -> Pair<Any, Color>(NovaHalo.Red, Color.White)
    }
    val circle = Modifier
        .size(size)
        .clip(CircleShape)
        .let { if (fill is Brush) it.background(fill) else it.background(fill as Color) }
        .let { if (button.style == NovaHaloButtonStyle.Neutral) it.border(1.dp, NovaHalo.NeutralBorder, CircleShape) else it }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .alpha(if (button.enabled) 1f else 0.4f)
            .clickable(enabled = button.enabled, role = Role.Button, onClick = button.onClick)
            .semantics {
                contentDescription = button.contentDescription
                role = Role.Button
                button.stateDescription?.let { this.stateDescription = it }
            }
            .padding(horizontal = 2.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = circle) {
            Icon(
                painter = painterResource(id = button.icon),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(size * 0.38f)
            )
        }
        Text(
            text = button.label,
            color = NovaHalo.TextPrimary,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = size + 8.dp)
                .padding(top = 8.dp)
                .clearAndSetSemantics { }
        )
    }
}

/**
 * Audio screen: logo fixed at the top. Phone: portrait and name in the free space, card at the bottom.
 * Tablet: portrait, name and card as one block, centred vertically.
 */
@Composable
fun NovaHaloStage(
    name: String,
    status: String?,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    phase: NovaHaloPhase,
    buttons: List<NovaHaloButton>,
    modifier: Modifier = Modifier,
    statusColor: Color = NovaHalo.TextSecondary,
    liveDot: Boolean = false,
    showPictureInPreview: Boolean = false,
    topStart: @Composable () -> Unit = {},
    nameTrailing: @Composable RowScope.() -> Unit = {},
    belowTitle: @Composable () -> Unit = {},
) {
    val wide = isCallWideLayout()
    val fontScale = LocalDensity.current.fontScale
    Box(modifier = modifier.fillMaxSize()) {
        NovaHaloBackdrop()
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
        ) {
            val reserved = if (wide) 420.dp else 380.dp
            val portraitCap = ((maxHeight - reserved) / 1.7f).coerceAtLeast(96.dp)
            val compact = maxHeight < NOVA_HALO_COMPACT_HEIGHT_DP.dp
            val buttonWidth = (maxWidth - 48.dp).coerceAtLeast(NovaHalo.ButtonMinSize)
            val buttonRows = novaHaloButtonRowCount(buttons.size, novaHaloButtonsPerRow(buttonWidth.value))
            val scroll = novaHaloStageScrolls(
                compactHeight = compact,
                fontScale = fontScale,
                buttonRows = buttonRows,
                wideLayout = wide,
            )
            val portraitAndTitle: @Composable () -> Unit = {
                NovaHaloPortrait(
                    name = name,
                    avatarAsset = avatarAsset,
                    accentId = accentId,
                    phase = phase,
                    showPictureInPreview = showPictureInPreview,
                    maxSize = portraitCap,
                )
                NovaHaloTitle(
                    name = name,
                    status = status,
                    statusColor = statusColor,
                    liveDot = liveDot,
                    nameTrailing = nameTrailing,
                )
                belowTitle()
            }
            val columnModifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .padding(top = 24.dp, bottom = 16.dp)
            when {
                scroll -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = columnModifier.verticalScroll(rememberScrollState())
                ) {
                    NovaHaloWordmark()
                    portraitAndTitle()
                    Spacer(modifier = Modifier.height(16.dp))
                    NovaHaloControlCard(buttons = buttons)
                }
                wide -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = columnModifier) {
                    NovaHaloWordmark()
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            portraitAndTitle()
                            Spacer(modifier = Modifier.height(32.dp))
                            NovaHaloControlCard(buttons = buttons)
                        }
                    }
                }
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = columnModifier) {
                    NovaHaloWordmark()
                    Spacer(modifier = Modifier.weight(1f))
                    portraitAndTitle()
                    Spacer(modifier = Modifier.weight(1f))
                    NovaHaloControlCard(buttons = buttons)
                }
            }
        }
        topStart()
    }
}

/** Collapse (move the app to the background). TalkBack reaches it first. */
@Composable
fun NovaHaloMinimiseButton(onMinimise: () -> Unit) {
    IconButton(
        onClick = onMinimise,
        modifier = Modifier
            .padding(top = 16.dp, start = 6.dp)
            .semantics { traversalIndex = -1f }
            .rotate(180f)
    ) {
        Image(
            painter = painterResource(id = com.wire.android.ui.common.R.drawable.ic_collapse),
            contentDescription = stringResource(id = R.string.calling_minimize_view),
        )
    }
}

/**
 * Same permission check as [com.wire.android.ui.calling.controlbuttons.CameraButton]:
 * the click always goes through the camera permission flow, including when the camera is already on.
 */
@Composable
fun rememberCallingCameraClick(
    onCameraButtonClicked: () -> Unit,
    onPermissionPermanentlyDenied: () -> Unit,
): () -> Unit {
    val cameraPermissionCheck = rememberCameraPermissionFlow(
        onPermissionGranted = {
            appLogger.d("Camera permission granted")
            onCameraButtonClicked()
        },
        onPermissionDenied = { },
        onPermissionPermanentlyDenied = onPermissionPermanentlyDenied,
    )
    return cameraPermissionCheck::launch
}

@Composable
fun novaHaloMicButton(isMuted: Boolean, onClick: () -> Unit, muteLabel: Boolean): NovaHaloButton = NovaHaloButton(
    icon = if (isMuted) R.drawable.ic_microphone_off else R.drawable.ic_microphone_on,
    label = stringResource(if (muteLabel) R.string.calling_halo_mute else R.string.calling_halo_microphone),
    contentDescription = stringResource(
        if (isMuted) R.string.content_description_calling_unmute_call else R.string.content_description_calling_mute_call
    ),
    style = if (isMuted) NovaHaloButtonStyle.Active else NovaHaloButtonStyle.Neutral,
    onClick = onClick,
)

@Composable
fun novaHaloSpeakerButton(isSpeakerOn: Boolean, onClick: () -> Unit): NovaHaloButton = NovaHaloButton(
    icon = if (isSpeakerOn) R.drawable.ic_speaker_on else R.drawable.ic_speaker_off,
    label = stringResource(R.string.calling_halo_speaker),
    contentDescription = stringResource(
        if (isSpeakerOn) R.string.content_description_calling_turn_speaker_off else R.string.content_description_calling_turn_speaker_on
    ),
    style = if (isSpeakerOn) NovaHaloButtonStyle.Active else NovaHaloButtonStyle.Neutral,
    onClick = onClick,
)

@Composable
fun novaHaloCameraButton(isCameraOn: Boolean, onClick: () -> Unit): NovaHaloButton = NovaHaloButton(
    icon = if (isCameraOn) R.drawable.ic_camera_on else R.drawable.ic_camera_off,
    label = stringResource(R.string.calling_halo_camera),
    contentDescription = stringResource(
        if (isCameraOn) R.string.content_description_calling_turn_camera_off else R.string.content_description_calling_turn_camera_on
    ),
    style = if (isCameraOn) NovaHaloButtonStyle.Active else NovaHaloButtonStyle.Neutral,
    onClick = onClick,
)

@Composable
fun novaHaloEndButton(onClick: () -> Unit, leave: Boolean = false): NovaHaloButton = NovaHaloButton(
    icon = R.drawable.ic_call_reject,
    label = stringResource(if (leave) R.string.calling_halo_leave else R.string.calling_halo_end),
    contentDescription = stringResource(R.string.content_description_calling_hang_up_call),
    style = NovaHaloButtonStyle.Danger,
    onClick = onClick,
)

/** Name, status and the end-to-end line as a pill, top start of a video call. */
@Composable
fun NovaHaloVideoHeader(
    name: String,
    status: String?,
    modifier: Modifier = Modifier,
    topPadding: Dp = 64.dp,
    endPadding: Dp = 120.dp,
    statusColor: Color = NovaHalo.TextSecondary,
) {
    Column(modifier = modifier.padding(start = 20.dp, top = topPadding, end = endPadding)) {
        Text(
            text = name,
            color = NovaHalo.TextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() }
        )
        if (!status.isNullOrBlank()) {
            Text(text = status, color = statusColor, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp))
        }
        NovaHaloEncryptionLine(
            modifier = Modifier
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0x99101418))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/** Active 1:1 audio: logo, still portrait, name, optional teal status. Buttons sit in the card below. */
@Composable
fun NovaHaloActiveIdentity(
    name: String,
    status: String?,
    liveDot: Boolean,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    modifier: Modifier = Modifier,
    statusColor: Color = if (liveDot) NovaHalo.Teal else NovaHalo.TextSecondary,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val portraitCap = ((maxHeight - 220.dp) / 1.7f).coerceAtLeast(96.dp)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)
        ) {
            NovaHaloWordmark()
            Spacer(modifier = Modifier.weight(1f))
            NovaHaloPortrait(
                name = name,
                avatarAsset = avatarAsset,
                accentId = accentId,
                phase = NovaHaloPhase.Active,
                maxSize = portraitCap,
            )
            NovaHaloTitle(
                name = name,
                status = status,
                statusColor = statusColor,
                liveDot = liveDot,
            )
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

fun novaHaloFormatDuration(totalSeconds: Long): String {
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = SECONDS_PER_MINUTE * SECONDS_PER_MINUTE
private const val NOVA_HALO_COMPACT_HEIGHT_DP = 560

/** 48 dp circle plus the button's horizontal padding. 272 dp fits five buttons on one row. */
internal const val NOVA_HALO_BUTTON_SLOT_DP = 52f

/** Above this font scale a phone scrolls so two-line labels stay on screen. */
internal const val NOVA_HALO_SCROLL_FONT_SCALE = 1.15f

fun novaHaloButtonsPerRow(availableWidthDp: Float): Int {
    if (availableWidthDp < NOVA_HALO_BUTTON_SLOT_DP) return 1
    return (availableWidthDp / NOVA_HALO_BUTTON_SLOT_DP).toInt().coerceAtLeast(1)
}

fun novaHaloButtonRowCount(buttonCount: Int, perRow: Int): Int {
    if (buttonCount <= 0) return 0
    val row = perRow.coerceAtLeast(1)
    return (buttonCount + row - 1) / row
}

/**
 * A phone scrolls when it is short, the text is large, or the buttons wrap.
 * A tablet stays one centred block and scrolls only when the height is short.
 */
fun novaHaloStageScrolls(
    compactHeight: Boolean,
    fontScale: Float,
    buttonRows: Int,
    wideLayout: Boolean,
): Boolean = when {
    wideLayout -> compactHeight
    compactHeight -> true
    fontScale > NOVA_HALO_SCROLL_FONT_SCALE -> true
    else -> buttonRows > 1
}
