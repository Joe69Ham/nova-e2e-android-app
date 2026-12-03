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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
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
import kotlin.math.ceil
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
    val brush = remember {
        Brush.verticalGradient(
            listOf(NovaHalo.Background, NovaHalo.BackgroundMid, NovaHalo.Background)
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(brush)
    )
}

@Composable
fun NovaHaloWordmark(modifier: Modifier = Modifier) {
    val wide = isCallWideLayout()
    val encrypted = stringResource(R.string.calling_halo_end_to_end_encrypted)
        .uppercase(LocalLocale.current.platformLocale)
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painter = painterResource(id = R.drawable.nova_wortmarke),
            contentDescription = encrypted,
            modifier = Modifier.size(
                width = if (wide) 230.dp else 170.dp,
                height = if (wide) 58.dp else 43.dp
            )
        )
        Text(
            text = encrypted,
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
    drawInitials: Boolean = true,
) {
    val config = LocalConfiguration.current
    val wide = isCallWideLayout()
    var portrait = config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION
    if (wide) portrait = min(portrait, NovaHalo.PortraitMaxWide)
    if (maxSize != Dp.Unspecified) portrait = min(portrait, maxSize)
    val animate = novaHaloRingAnimates(phase, rememberSystemAnimationsEnabled())
    val stage = portrait * NOVA_HALO_PORTRAIT_STAGE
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
            NovaHaloStaticRing(
                size = portrait + ringWidth * 6,
                width = ringWidth,
                modifier = Modifier.alpha(dimAlpha),
            )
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
        } else if (drawInitials) {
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
    val density = LocalDensity.current
    Spacer(
        modifier = modifier.drawWithCache {
            val radius = with(density) { portrait.toPx() } / 2f * 1.6f
            // CacheDrawScope is not a DrawScope, so DrawScope.center is not in scope here.
            val glowCenter = Offset(size.width / 2f, size.height / 2f)
            val brush = Brush.radialGradient(
                colors = listOf(NovaHalo.Teal.copy(alpha = if (dimmed) 0.06f else 0.16f), Color.Transparent),
                center = glowCenter,
                radius = radius,
            )
            onDrawBehind {
                drawCircle(brush = brush, radius = radius)
            }
        }
    )
}

@Composable
private fun NovaHaloStaticRing(size: Dp, width: Dp, modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val strokeWidth = width.toPx()
                val stroke = Stroke(width = strokeWidth)
                val radius = this.size.minDimension / 2f - strokeWidth / 2f
                onDrawBehind {
                    drawCircle(brush = NovaHalo.RingGradient, radius = radius, style = stroke)
                }
            }
    )
}

@Composable
private fun NovaHaloRotatingRing(size: Dp, width: Dp) {
    val transition = rememberInfiniteTransition(label = "halo-ring")
    // Read inside graphicsLayer so a frame does not recompose this composable.
    val angle = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(NovaHalo.RING_ROTATION_MS, easing = LinearEasing)),
        label = "halo-ring-angle"
    )
    Spacer(
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = angle.value }
            .drawWithCache {
                val strokeWidth = width.toPx()
                val stroke = Stroke(width = strokeWidth)
                val radius = this.size.minDimension / 2f - strokeWidth / 2f
                onDrawBehind {
                    drawCircle(brush = NovaHalo.RingGradient, radius = radius, style = stroke)
                }
            }
    )
}

/** Breathing glow (±6%, 1.4 s) and three offset ASCII rings (1.2 s each, fainter outward). */
@Composable
private fun NovaHaloAnimatedLayers(modifier: Modifier, portrait: Dp) {
    val transition = rememberInfiniteTransition(label = "halo")
    val breath = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(NovaHalo.GLOW_BREATH_MS), RepeatMode.Reverse),
        label = "halo-breath"
    )
    val progress = transition.animateFloat(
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
    val density = LocalDensity.current
    Spacer(
        modifier = modifier.drawWithCache {
            val portraitRadius = with(density) { portrait.toPx() } / 2f
            val glowRadius = portraitRadius * 1.6f
            val glowCenter = Offset(size.width / 2f, size.height / 2f)
            val glowBrush = Brush.radialGradient(
                colors = listOf(NovaHalo.Teal.copy(alpha = 0.20f), Color.Transparent),
                center = glowCenter,
                radius = glowRadius,
            )
            val spacing = NOVA_HALO_GLYPH_SPACING_DP.dp.toPx()
            onDrawBehind {
                val breathValue = breath.value
                val progressValue = progress.value
                drawCircle(
                    brush = glowBrush,
                    radius = portraitRadius * (1.5f + 0.09f * breathValue),
                    alpha = 0.55f + 0.45f * breathValue,
                )
                val maxOut = size.minDimension / 2f
                repeat(NovaHalo.DOT_RING_COUNT) { ring ->
                    val phase = (progressValue + ring.toFloat() / NovaHalo.DOT_RING_COUNT) % 1f
                    val radius = portraitRadius * 1.08f + (maxOut - portraitRadius * 1.08f) * phase
                    val alpha = (1f - phase) * 0.85f
                    val count = novaHaloGlyphCount(
                        circumferencePx = (NOVA_HALO_FULL_TURN * PI * radius.toDouble()).toFloat(),
                        spacingPx = spacing,
                    )
                    if (count <= 0) return@repeat
                    val vectors = novaHaloGlyphVectors(count)
                    val turn = ring.toFloat() * NOVA_HALO_GLYPH_RING_TURN
                    val cosTurn = cos(turn)
                    val sinTurn = sin(turn)
                    for (index in 0 until count) {
                        val glyphIndex = ((index * 7 + ring * 3) % glyphs.size).let { slot ->
                            if (phase > 0.55f) slot % 2 else slot
                        }
                        val layout = glyphs[glyphIndex]
                        val dirX = vectors.cos[index] * cosTurn - vectors.sin[index] * sinTurn
                        val dirY = vectors.sin[index] * cosTurn + vectors.cos[index] * sinTurn
                        val x = center.x + radius * dirX - layout.size.width / 2f
                        val y = center.y + radius * dirY - layout.size.height / 2f
                        drawText(layout, color = NovaHalo.Teal.copy(alpha = alpha), topLeft = Offset(x, y))
                    }
                }
            }
        }
    )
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
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = name,
                color = NovaHalo.TextPrimary,
                fontSize = if (wide) 40.sp else 30.sp,
                lineHeight = if (wide) 46.sp else 36.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { heading() }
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

/** Glass card. [plan] decides size, rows and whether the encryption line stays, so the card fits. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NovaHaloControlCard(
    buttons: List<NovaHaloButton>,
    plan: NovaHaloCardPlan,
    modifier: Modifier = Modifier,
) {
    val wide = isCallWideLayout()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .widthIn(max = if (wide) NOVA_HALO_CARD_MAX_WIDTH_DP.dp else Dp.Unspecified)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(NovaHalo.CardFill)
            .border(1.dp, NovaHalo.CardBorder, RoundedCornerShape(28.dp))
            .padding(
                top = plan.padTopDp.dp,
                bottom = plan.padBottomDp.dp,
                start = NOVA_HALO_CARD_PAD_H_DP.dp,
                end = NOVA_HALO_CARD_PAD_H_DP.dp,
            )
    ) {
        if (plan.showEncryption) {
            NovaHaloEncryptionLine()
            Spacer(modifier = Modifier.height(NOVA_HALO_ENCRYPTION_GAP_DP.dp))
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(plan.rowGapDp.dp),
            maxItemsInEachRow = plan.perRow.coerceAtLeast(1),
        ) {
            buttons.forEach { button ->
                NovaHaloRoundButton(
                    button = button,
                    size = plan.buttonSizeDp.dp,
                    showLabel = plan.showLabels,
                    labelWidth = plan.labelWidthDp.dp,
                    labelLines = plan.labelLines,
                )
            }
        }
    }
}

/**
 * Ongoing video: one row of round halo buttons, the same height as the 58761 control row.
 * Labels stay off this row so large text cannot push the video stage down.
 * TalkBack still hears each button: [NovaHaloRoundButton] keeps the full content description.
 */
@Composable
fun NovaHaloCompactControlBar(
    buttons: List<NovaHaloButton>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = NOVA_HALO_VIDEO_PAD_TOP_DP.dp, bottom = NOVA_HALO_VIDEO_PAD_BOTTOM_DP.dp)
    ) {
        // Receiver only. A lambda parameter is a second argument and does not match this overload.
        val boxMaxWidth = maxWidth
        val size = novaHaloCompactButtonDp(boxMaxWidth.value, buttons.size).dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            buttons.forEach { button ->
                NovaHaloRoundButton(
                    button = button,
                    size = size,
                    showLabel = false,
                    labelWidth = size,
                    labelLines = 0,
                )
            }
        }
    }
}

@Composable
fun NovaHaloEncryptionLine(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.calling_halo_end_to_end_encrypted)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = label
            }
    ) {
        Icon(
            painter = painterResource(id = com.wire.android.ui.common.R.drawable.ic_lock),
            contentDescription = null,
            tint = NovaHalo.TextSecondary,
            modifier = Modifier.size(NOVA_HALO_ENCRYPTION_ICON_DP.dp)
        )
        Text(
            text = label,
            color = NovaHalo.TextSecondary,
            fontSize = NOVA_HALO_ENCRYPTION_TEXT_SP.sp,
            lineHeight = (NOVA_HALO_ENCRYPTION_TEXT_SP * NOVA_HALO_ENCRYPTION_LINE_FACTOR).sp,
            textAlign = TextAlign.Center,
            softWrap = true,
            modifier = Modifier
                .padding(start = NOVA_HALO_ENCRYPTION_TEXT_GAP_DP.dp)
                .weight(1f, fill = false)
                .clearAndSetSemantics { }
        )
    }
}

@Composable
private fun NovaHaloRoundButton(
    button: NovaHaloButton,
    size: Dp,
    showLabel: Boolean,
    labelWidth: Dp,
    labelLines: Int,
) {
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
            .widthIn(max = maxOf(labelWidth, size))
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
        if (showLabel) {
            Text(
                text = button.label,
                color = NovaHalo.TextPrimary,
                fontSize = NOVA_HALO_LABEL_SP.sp,
                lineHeight = (NOVA_HALO_LABEL_SP * NOVA_HALO_LABEL_LINE_FACTOR).sp,
                textAlign = TextAlign.Center,
                softWrap = true,
                maxLines = labelLines.coerceAtLeast(1),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = NOVA_HALO_LABEL_TOP_DP.dp)
                    .clearAndSetSemantics { }
            )
        }
    }
}

/**
 * Audio screen. The control card stays at the bottom. The portrait, name and hints
 * use the space above it and scroll when that measured content does not fit.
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
    val config = LocalConfiguration.current
    var natural = config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION
    if (wide) natural = min(natural, NovaHalo.PortraitMaxWide)
    Box(modifier = modifier.fillMaxSize()) {
        NovaHaloBackdrop()
        NovaHaloCardColumn(
            buttons = buttons,
            fontScale = fontScale,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = NOVA_HALO_STAGE_HORIZONTAL_INSET_DP.dp)
                .padding(bottom = NOVA_HALO_STAGE_BOTTOM_INSET_DP.dp),
            identity = { availableHeight ->
                val portraitCap = novaHaloShownPortraitDp(
                    availableHeightDp = availableHeight.value,
                    naturalPortraitDp = natural.value,
                    fontScale = fontScale,
                )
                val loadPicture = novaHaloMayLoadProfilePicture(cameraPreview = false)
                NovaHaloWordmark()
                if (portraitCap > 0f) {
                    NovaHaloPortrait(
                        name = name,
                        avatarAsset = avatarAsset.takeIf { loadPicture },
                        accentId = accentId,
                        phase = phase,
                        showPictureInPreview = showPictureInPreview && loadPicture,
                        maxSize = portraitCap.dp,
                    )
                }
                NovaHaloTitle(
                    name = name,
                    status = status,
                    statusColor = statusColor,
                    liveDot = liveDot,
                    nameTrailing = nameTrailing,
                )
                belowTitle()
            },
        )
        Box(
            modifier = Modifier
                .systemBarsPadding()
                .align(Alignment.TopStart)
        ) {
            topStart()
        }
    }
}

/**
 * Local camera behind the caller. The control card is pinned to the bottom.
 * The same ringing portrait as the audio stage sits above the details, so the halo
 * does not depend on which layout is showing.
 */
@Composable
fun NovaHaloOverVideo(
    buttons: List<NovaHaloButton>,
    preview: @Composable () -> Unit,
    details: @Composable () -> Unit,
    name: String,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    onMinimise: () -> Unit,
    modifier: Modifier = Modifier,
    phase: NovaHaloPhase = NovaHaloPhase.Ringing,
    showPictureInPreview: Boolean = false,
) {
    val fontScale = LocalDensity.current.fontScale
    val wide = isCallWideLayout()
    val config = LocalConfiguration.current
    var natural = config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION
    if (wide) natural = min(natural, NovaHalo.PortraitMaxWide)
    // 58761 showed the self preview and the caller text here, and did not load a profile photo.
    val loadPicture = novaHaloMayLoadProfilePicture(cameraPreview = true)
    Box(modifier = modifier.fillMaxSize()) {
        preview()
        NovaHaloCardColumn(
            buttons = buttons,
            fontScale = fontScale,
            requireEncryption = true,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = NOVA_HALO_STAGE_HORIZONTAL_INSET_DP.dp)
                .padding(bottom = NOVA_HALO_STAGE_BOTTOM_INSET_DP.dp),
            identity = { availableHeight ->
                val portraitCap = novaHaloShownPortraitDp(
                    availableHeightDp = availableHeight.value,
                    naturalPortraitDp = natural.value,
                    fontScale = fontScale,
                )
                if (portraitCap > 0f) {
                    NovaHaloPortrait(
                        name = name,
                        avatarAsset = avatarAsset.takeIf { loadPicture },
                        accentId = accentId,
                        phase = phase,
                        showPictureInPreview = showPictureInPreview && loadPicture,
                        maxSize = portraitCap.dp,
                        // 58761 drew no portrait here. Do not paint initials from the caller's name either.
                        drawInitials = loadPicture,
                    )
                }
                details()
            },
        )
        Box(
            modifier = Modifier
                .systemBarsPadding()
                .align(Alignment.TopStart)
        ) {
            NovaHaloMinimiseButton(onMinimise)
        }
    }
}

/**
 * The control card is pinned to the bottom and is never scrolled.
 * Only the portrait, name and hints use the space above it.
 */
@Composable
private fun NovaHaloCardColumn(
    buttons: List<NovaHaloButton>,
    fontScale: Float,
    modifier: Modifier = Modifier,
    requireEncryption: Boolean = false,
    identity: @Composable (availableHeight: Dp) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val wide = isCallWideLayout()
        // Copy bounds here. Nested modifiers cannot see this implicit receiver.
        val boxMaxHeight = maxHeight
        val boxMaxWidth = maxWidth
        val bounded = constraints.hasBoundedHeight && boxMaxHeight.value.isFinite()
        val viewportHeight = if (bounded) boxMaxHeight.value else NOVA_HALO_UNBOUNDED_HEIGHT_DP
        val controlsWidth = novaHaloCardInnerWidthDp(boxMaxWidth.value, wide)
        val cardBudget = if (bounded) {
            novaHaloCardBudgetDp(viewportHeight, fontScale, controlsWidth, requireEncryption)
        } else {
            viewportHeight
        }
        val plan = novaHaloResolveCard(
            controlsWidthDp = controlsWidth,
            viewportHeightDp = cardBudget,
            fontScale = fontScale,
            buttonCount = buttons.size,
            wide = wide,
            requireEncryption = requireEncryption,
        )
        if (!bounded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                identity(Dp.Infinity)
                NovaHaloControlCard(buttons = buttons, plan = plan)
            }
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        var slotPx by remember { mutableIntStateOf(0) }
        var identityPx by remember { mutableIntStateOf(0) }
        val estimatedSlot = (viewportHeight - plan.heightDp).coerceAtLeast(0f)
        val slotDp = if (slotPx == 0) {
            estimatedSlot
        } else {
            with(density) { slotPx.toDp().value }
        }
        val identityDp = with(density) { identityPx.toDp().value }
        val scroll = novaHaloIdentityScrolls(
            availableHeightDp = slotDp,
            measuredContentHeightDp = identityDp,
            fontScale = fontScale,
        )
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onSizeChanged { slotPx = it.height }
                    .verticalScroll(rememberScrollState(), enabled = scroll)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { identityPx = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    identity(slotDp.dp)
                }
            }
            NovaHaloControlCard(buttons = buttons, plan = plan)
        }
    }
}

/** Ongoing audio: the same pinned card, fitted to the space under the top bar. */
@Composable
internal fun NovaHaloFittingControls(
    buttons: List<NovaHaloButton>,
    availableHeightDp: Float,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    val wide = isCallWideLayout()
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val boxMaxWidth = maxWidth
        val controlsWidth = novaHaloCardInnerWidthDp(boxMaxWidth.value, wide)
        val plan = novaHaloResolveCard(
            controlsWidthDp = controlsWidth,
            viewportHeightDp = availableHeightDp,
            fontScale = fontScale,
            buttonCount = buttons.size,
            wide = wide,
        )
        NovaHaloControlCard(buttons = buttons, plan = plan)
    }
}

/**
 * Scrolls [content] only when its measured height, plus a margin that grows with [fontScale],
 * is taller than the space this column was given.
 */
@Composable
private fun NovaHaloFittingColumn(
    fontScale: Float,
    modifier: Modifier = Modifier,
    centerWhenShort: Boolean = true,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        // heightIn(min = maxHeight) loses the implicit receiver. Keep the value in a local.
        val boxMaxHeight = maxHeight
        if (!boxMaxHeight.value.isFinite()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        var measuredHeightPx by remember { mutableIntStateOf(0) }
        val measuredDp = with(density) { measuredHeightPx.toDp().value }
        val scroll = novaHaloIdentityScrolls(
            availableHeightDp = boxMaxHeight.value,
            measuredContentHeightDp = measuredDp,
            fontScale = fontScale,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(boxMaxHeight)
                .verticalScroll(rememberScrollState(), enabled = scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (centerWhenShort && !scroll) Modifier.heightIn(min = boxMaxHeight) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (centerWhenShort && !scroll) Arrangement.Center else Arrangement.Top,
            ) {
                Column(
                    modifier = Modifier.onSizeChanged { measuredHeightPx = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    content()
                }
            }
        }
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
    stateDescription = stringResource(
        if (isMuted) R.string.calling_halo_state_muted else R.string.calling_halo_state_unmuted
    ),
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
    stateDescription = stringResource(
        if (isSpeakerOn) R.string.calling_halo_state_speaker_on else R.string.calling_halo_state_speaker_off
    ),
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
    stateDescription = stringResource(
        if (isCameraOn) R.string.calling_halo_state_camera_on else R.string.calling_halo_state_camera_off
    ),
)

@Composable
fun novaHaloEndButton(onClick: () -> Unit, leave: Boolean = false): NovaHaloButton = NovaHaloButton(
    icon = R.drawable.ic_call_reject,
    label = stringResource(if (leave) R.string.calling_halo_leave else R.string.calling_halo_end),
    contentDescription = stringResource(R.string.content_description_calling_hang_up_call),
    style = NovaHaloButtonStyle.Danger,
    onClick = onClick,
)

/** Active audio: logo, still portrait and name in the space above the control sheet. */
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
    val wide = isCallWideLayout()
    val fontScale = LocalDensity.current.fontScale
    val config = LocalConfiguration.current
    var natural = config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION
    if (wide) natural = min(natural, NovaHalo.PortraitMaxWide)
    BoxWithConstraints(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        val boxMaxHeight = maxHeight
        val portraitCap = novaHaloPortraitCapDp(
            availableHeightDp = boxMaxHeight.value,
            naturalPortraitDp = natural.value,
            fontScale = fontScale,
        ).dp
        NovaHaloFittingColumn(
            fontScale = fontScale,
            modifier = Modifier.fillMaxSize(),
        ) {
            NovaHaloWordmark()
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
        }
    }
}

/** Widest control label ("Microphone") at 13sp, plus padding. Grows with the font so the word is not cut. */
internal const val NOVA_HALO_BUTTON_SLOT_DP = 96f

/** Extra dp kept under the measured identity block for each step of font scale above 1. */
internal const val NOVA_HALO_SCROLL_SAFETY_DP = 16f

internal const val NOVA_HALO_PORTRAIT_TEXT_RESERVE_DP = 96f

internal const val NOVA_HALO_PORTRAIT_MIN_DP = 72f

/** Upper bound for one ASCII ring. Three rings stay well under the old 108 glyphs per frame. */
internal const val NOVA_HALO_MAX_GLYPHS_PER_RING = 16

fun novaHaloButtonSlotDp(fontScale: Float): Float {
    val scale = when {
        fontScale.isNaN() || fontScale < 1f -> 1f
        fontScale > 3f -> 3f
        else -> fontScale
    }
    return NOVA_HALO_BUTTON_SLOT_DP * scale
}

fun novaHaloButtonsPerRow(availableWidthDp: Float, fontScale: Float = 1f): Int {
    val slot = novaHaloButtonSlotDp(fontScale)
    if (availableWidthDp < slot) return 1
    return (availableWidthDp / slot).toInt().coerceAtLeast(1)
}

fun novaHaloButtonRowCount(buttonCount: Int, perRow: Int): Int {
    if (buttonCount <= 0) return 0
    val row = perRow.coerceAtLeast(1)
    return (buttonCount + row - 1) / row
}

/**
 * Hang-up is the last button. It is on screen when its row is one of [visibleRows].
 * The card shows every row it needs, so callers pass the full row count.
 */
fun novaHaloHangUpVisible(buttonCount: Int, perRow: Int, visibleRows: Int): Boolean {
    if (buttonCount <= 0) return true
    val hangUpRow = (buttonCount - 1) / perRow.coerceAtLeast(1)
    return hangUpRow < visibleRows.coerceAtLeast(1)
}

/**
 * [measuredContentHeightDp] is the identity block laid out at the current font scale.
 * [fontScale] adds a few dp so the last line is not flush with the card.
 * There is no fixed screen-height cutoff.
 */
fun novaHaloIdentityScrolls(
    availableHeightDp: Float,
    measuredContentHeightDp: Float,
    fontScale: Float,
): Boolean {
    if (measuredContentHeightDp <= 0f) return false
    if (availableHeightDp <= 0f) return true
    val scale = when {
        fontScale.isNaN() || fontScale < 1f -> 1f
        else -> fontScale
    }
    val safety = NOVA_HALO_SCROLL_SAFETY_DP * (scale - 1f)
    return measuredContentHeightDp + safety > availableHeightDp
}

/** Shrinks the portrait so the name still has room. Scroll is decided separately from the measured block. */
fun novaHaloPortraitCapDp(availableHeightDp: Float, naturalPortraitDp: Float, fontScale: Float): Float {
    if (naturalPortraitDp <= 0f) return 0f
    val scale = when {
        fontScale.isNaN() || fontScale < 1f -> 1f
        else -> fontScale
    }
    val fromHeight = (availableHeightDp - NOVA_HALO_PORTRAIT_TEXT_RESERVE_DP * scale) / NOVA_HALO_PORTRAIT_STAGE
    val capped = if (fromHeight.isFinite()) fromHeight else naturalPortraitDp
    val floor = minOf(NOVA_HALO_PORTRAIT_MIN_DP, naturalPortraitDp)
    return naturalPortraitDp.coerceAtMost(capped).coerceAtLeast(floor)
}

fun novaHaloGlyphCount(circumferencePx: Float, spacingPx: Float): Int {
    if (circumferencePx <= 0f || spacingPx <= 0f) return 0
    return (circumferencePx / spacingPx).toInt().coerceIn(NOVA_HALO_MIN_GLYPHS_PER_RING, NOVA_HALO_MAX_GLYPHS_PER_RING)
}

internal const val NOVA_HALO_PORTRAIT_STAGE = 1.7f

internal const val NOVA_HALO_STAGE_HORIZONTAL_INSET_DP = 16f

internal const val NOVA_HALO_STAGE_BOTTOM_INSET_DP = 12f

internal const val NOVA_HALO_CARD_PAD_H_DP = 8f

internal const val NOVA_HALO_CARD_PAD_TOP_DP = 16f

internal const val NOVA_HALO_CARD_PAD_BOTTOM_DP = 18f

internal const val NOVA_HALO_CARD_MAX_WIDTH_DP = 640f

internal const val NOVA_HALO_ENCRYPTION_GAP_DP = 14f

internal const val NOVA_HALO_ENCRYPTION_ICON_DP = 14f

internal const val NOVA_HALO_ENCRYPTION_TEXT_SP = 14f

internal const val NOVA_HALO_ENCRYPTION_TEXT_GAP_DP = 6f

internal const val NOVA_HALO_ENCRYPTION_LINE_FACTOR = 1.25f

/** "Ende-zu-Ende-verschlüsselt" is the longest translation this line has to wrap. */
internal const val NOVA_HALO_ENCRYPTION_CHARS = 26

internal const val NOVA_HALO_ENCRYPTION_CHAR_EM = 0.56f

internal const val NOVA_HALO_MAX_ENCRYPTION_LINES = 4

/** 24 dp banner row plus the divider above and below it. */
internal const val NOVA_HALO_CLASSIFICATION_BANNER_DP = 26f

/** One name line kept above the pinned card, before font scale. */
internal const val NOVA_HALO_IDENTITY_RESERVE_DP = 48f

internal const val NOVA_HALO_LABEL_SP = 13f

internal const val NOVA_HALO_LABEL_TOP_DP = 8f

internal const val NOVA_HALO_LABEL_LINE_FACTOR = 1.25f

internal const val NOVA_HALO_LABEL_CHAR_EM = 0.56f

internal const val NOVA_HALO_LONGEST_LABEL_CHARS = 12

internal const val NOVA_HALO_MAX_LABEL_LINES = 4

internal const val NOVA_HALO_ROW_GAP_DP = 12f

internal const val NOVA_HALO_BUTTON_PHONE_DP = 72f

internal const val NOVA_HALO_BUTTON_PHONE_FIVE_DP = 64f

internal const val NOVA_HALO_BUTTON_WIDE_DP = 84f

internal const val NOVA_HALO_BUTTON_WIDE_FIVE_DP = 76f

internal const val NOVA_HALO_BUTTON_MIN_DP = 48f

internal const val NOVA_HALO_FIT_GUTTER_DP = 8f

internal const val NOVA_HALO_ROW_GUTTER_DP = 4f

internal const val NOVA_HALO_COMPACT_PAD_V_DP = 8f

internal const val NOVA_HALO_COMPACT_ROW_GAP_DP = 4f

internal const val NOVA_HALO_COMPACT_BUTTON_DP = 48f

internal const val NOVA_HALO_CARD_HEIGHT_SAFETY_DP = 12f

internal const val NOVA_HALO_VIDEO_BUTTON_DP = 56f

internal const val NOVA_HALO_VIDEO_PAD_TOP_DP = 4f

internal const val NOVA_HALO_VIDEO_PAD_BOTTOM_DP = 8f

internal const val NOVA_HALO_VIDEO_GAP_DP = 8f

internal const val NOVA_HALO_SHEET_HANDLE_DP = 32f

internal const val NOVA_HALO_ONGOING_PANEL_MAX_DP = 480f

internal const val NOVA_HALO_UNBOUNDED_HEIGHT_DP = 10_000f

internal const val NOVA_HALO_MIN_USEFUL_PORTRAIT_DP = 32f

internal const val NOVA_HALO_MIN_GLYPHS_PER_RING = 12

internal const val NOVA_HALO_GLYPH_SPACING_DP = 18f

internal const val NOVA_HALO_GLYPH_RING_TURN = 0.21f

internal const val NOVA_HALO_FULL_TURN = 2.0

internal const val NOVA_HALO_BOTH_EDGES = 2f

/**
 * Camera preview (the self view on an incoming or outgoing call) must not load a profile photo.
 * 58761 showed that photo only on the audio ringing screen.
 */
internal fun novaHaloMayLoadProfilePicture(cameraPreview: Boolean): Boolean = !cameraPreview

/** Inner width of the glass card. On a tablet the card stops at 640 dp, then the horizontal padding comes off. */
internal fun novaHaloCardInnerWidthDp(columnWidthDp: Float, wide: Boolean): Float {
    val outer = if (wide) minOf(columnWidthDp, NOVA_HALO_CARD_MAX_WIDTH_DP) else columnWidthDp
    return (outer - NOVA_HALO_BOTH_EDGES * NOVA_HALO_CARD_PAD_H_DP).coerceAtLeast(0f)
}

internal fun novaHaloIdentityReserveDp(fontScale: Float): Float =
    NOVA_HALO_IDENTITY_RESERVE_DP * novaHaloSaneFontScale(fontScale)

/**
 * Height the card may use. A name line stays above it when the remaining height still holds
 * an icon row (and the encryption hint, when the card is not allowed to drop it).
 * [viewportHeightDp] is the measured column, after system bars.
 */
internal fun novaHaloCardBudgetDp(
    viewportHeightDp: Float,
    fontScale: Float,
    innerWidthDp: Float = 0f,
    requireEncryption: Boolean = false,
): Float {
    if (viewportHeightDp <= 0f) return 0f
    val reserve = novaHaloIdentityReserveDp(fontScale)
    val encryption = if (requireEncryption) novaHaloEncryptionBlockDp(innerWidthDp, fontScale) else 0f
    val minCard = NOVA_HALO_COMPACT_PAD_V_DP * NOVA_HALO_BOTH_EDGES +
        NOVA_HALO_COMPACT_BUTTON_DP + NOVA_HALO_CARD_HEIGHT_SAFETY_DP + encryption
    val withReserve = viewportHeightDp - reserve
    return when {
        withReserve >= minCard -> withReserve
        viewportHeightDp > minCard -> minCard
        else -> viewportHeightDp
    }
}

/** Ongoing audio: screen, minus the measured top bar, navigation inset, drag handle and classification banner. */
internal fun novaHaloOngoingViewportDp(
    screenHeightDp: Float,
    topBarDp: Float,
    navigationBarDp: Float = 0f,
    bannerDp: Float = NOVA_HALO_CLASSIFICATION_BANNER_DP,
): Float = (
    screenHeightDp - topBarDp - navigationBarDp - NOVA_HALO_SHEET_HANDLE_DP - bannerDp
).coerceAtLeast(0f)

/** How many lines the encryption hint needs once it is allowed to wrap. */
internal fun novaHaloEncryptionLineCount(innerWidthDp: Float, fontScale: Float): Int {
    val scale = novaHaloSaneFontScale(fontScale)
    val textWidth = (innerWidthDp - NOVA_HALO_ENCRYPTION_ICON_DP - NOVA_HALO_ENCRYPTION_TEXT_GAP_DP).coerceAtLeast(1f)
    val charWidth = NOVA_HALO_ENCRYPTION_CHAR_EM * NOVA_HALO_ENCRYPTION_TEXT_SP * scale
    val raw = ceil(NOVA_HALO_ENCRYPTION_CHARS * charWidth / textWidth).toInt()
    return raw.coerceIn(1, NOVA_HALO_MAX_ENCRYPTION_LINES)
}

/**
 * Accept, decline and hang-up sit in the pinned card, so they stay on screen
 * when that card is shorter than the viewport. Only the block above the card scrolls.
 * Width and height are the full screen, in dp. The card is planned from its inner width.
 */
fun novaHaloActionsVisible(
    screenWidthDp: Float,
    screenHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    wide: Boolean = false,
): Boolean {
    val columnWidth = (screenWidthDp - NOVA_HALO_BOTH_EDGES * NOVA_HALO_STAGE_HORIZONTAL_INSET_DP).coerceAtLeast(0f)
    val columnHeight = (screenHeightDp - NOVA_HALO_STAGE_BOTTOM_INSET_DP).coerceAtLeast(0f)
    val controlsWidth = novaHaloCardInnerWidthDp(columnWidth, wide)
    return novaHaloResolveCard(
        controlsWidthDp = controlsWidth,
        viewportHeightDp = novaHaloCardBudgetDp(columnHeight, fontScale, controlsWidth),
        fontScale = fontScale,
        buttonCount = buttonCount,
        wide = wide,
    ).fits
}

/** Ongoing audio sheet: same rule, after the top bar, navigation inset, drag handle and classification banner. */
fun novaHaloOngoingActionsVisible(
    screenWidthDp: Float,
    screenHeightDp: Float,
    topBarDp: Float,
    fontScale: Float,
    buttonCount: Int,
    wide: Boolean = false,
    navigationBarDp: Float = 0f,
    bannerDp: Float = NOVA_HALO_CLASSIFICATION_BANNER_DP,
): Boolean {
    val panel = minOf(screenWidthDp, NOVA_HALO_ONGOING_PANEL_MAX_DP)
    val columnWidth = (panel - NOVA_HALO_BOTH_EDGES * NOVA_HALO_STAGE_HORIZONTAL_INSET_DP).coerceAtLeast(0f)
    return novaHaloResolveCard(
        controlsWidthDp = novaHaloCardInnerWidthDp(columnWidth, wide = false),
        viewportHeightDp = novaHaloOngoingViewportDp(screenHeightDp, topBarDp, navigationBarDp, bannerDp),
        fontScale = fontScale,
        buttonCount = buttonCount,
        wide = wide,
    ).fits
}

/** 58761 control row: 4 dp + 56 dp + 8 dp, one row, independent of font scale. */
fun novaHaloCompactBarHeightDp(availableWidthDp: Float, buttonCount: Int): Float =
    NOVA_HALO_VIDEO_PAD_TOP_DP + novaHaloCompactButtonDp(availableWidthDp, buttonCount) + NOVA_HALO_VIDEO_PAD_BOTTOM_DP

fun novaHaloCompactButtonDp(availableWidthDp: Float, buttonCount: Int): Float {
    val fitted = if (buttonCount <= 0 || availableWidthDp <= 0f) {
        0f
    } else {
        val gaps = NOVA_HALO_VIDEO_GAP_DP * (buttonCount - 1).toFloat()
        (availableWidthDp - gaps) / buttonCount.toFloat()
    }
    return minOf(NOVA_HALO_VIDEO_BUTTON_DP, fitted).coerceAtLeast(0f)
}

/** Motion only while ringing, and only when the system has not switched animations off. */
fun novaHaloRingAnimates(phase: NovaHaloPhase, systemAnimationsEnabled: Boolean): Boolean =
    phase == NovaHaloPhase.Ringing && systemAnimationsEnabled

/**
 * Portrait for the space above the pinned card.
 * A very short slot drops the circle so the buttons keep the room.
 */
fun novaHaloShownPortraitDp(availableHeightDp: Float, naturalPortraitDp: Float, fontScale: Float): Float {
    val scale = novaHaloSaneFontScale(fontScale)
    val reserve = NOVA_HALO_PORTRAIT_TEXT_RESERVE_DP * scale
    val capped = novaHaloPortraitCapDp(availableHeightDp, naturalPortraitDp, fontScale)
    val shrunk = (availableHeightDp - reserve) / NOVA_HALO_PORTRAIT_STAGE
    return when {
        availableHeightDp <= 0f || naturalPortraitDp <= 0f -> 0f
        availableHeightDp <= reserve -> 0f
        capped * NOVA_HALO_PORTRAIT_STAGE <= availableHeightDp -> capped
        shrunk < NOVA_HALO_MIN_USEFUL_PORTRAIT_DP -> 0f
        else -> shrunk.coerceAtMost(naturalPortraitDp)
    }
}

internal data class NovaHaloCardPlan(
    val heightDp: Float,
    val buttonSizeDp: Float,
    val perRow: Int,
    val showLabels: Boolean,
    val showEncryption: Boolean,
    val padTopDp: Float,
    val padBottomDp: Float,
    val rowGapDp: Float,
    val labelLines: Int,
    val labelWidthDp: Float,
    val fits: Boolean,
)

internal fun novaHaloResolveCard(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    wide: Boolean,
    requireEncryption: Boolean = false,
): NovaHaloCardPlan = when {
    buttonCount <= 0 -> novaHaloEmptyCardPlan(fits = true)
    viewportHeightDp <= 0f -> novaHaloIconCardPlan(
        controlsWidthDp,
        viewportHeightDp,
        buttonCount,
        fontScale,
        showEncryption = requireEncryption,
    )
    else -> novaHaloFittingCard(
        controlsWidthDp,
        viewportHeightDp,
        fontScale,
        buttonCount,
        wide,
        requireEncryption,
    )
}

internal class NovaHaloGlyphVectors internal constructor(
    val cos: FloatArray,
    val sin: FloatArray,
)

private val novaHaloEmptyGlyphs = NovaHaloGlyphVectors(floatArrayOf(), floatArrayOf())

private val glyphVectorCache = HashMap<Int, NovaHaloGlyphVectors>()

private val glyphVectorLock = Any()

/** Unit vectors for one ring. The same count returns the same instance. */
internal fun novaHaloGlyphVectors(count: Int): NovaHaloGlyphVectors {
    val safe = count.coerceIn(0, NOVA_HALO_MAX_GLYPHS_PER_RING)
    return if (safe == 0) {
        novaHaloEmptyGlyphs
    } else {
        synchronized(glyphVectorLock) {
            glyphVectorCache.getOrPut(safe) { novaHaloBuildGlyphVectors(safe) }
        }
    }
}

private fun novaHaloBuildGlyphVectors(count: Int): NovaHaloGlyphVectors {
    val cosValues = FloatArray(count)
    val sinValues = FloatArray(count)
    for (index in 0 until count) {
        val angle = (NOVA_HALO_FULL_TURN * PI * index.toDouble() / count.toDouble()).toFloat()
        cosValues[index] = cos(angle)
        sinValues[index] = sin(angle)
    }
    return NovaHaloGlyphVectors(cosValues, sinValues)
}

private fun novaHaloSaneFontScale(fontScale: Float): Float = when {
    fontScale.isNaN() || fontScale < 1f -> 1f
    else -> fontScale
}

private fun novaHaloFittingCard(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    wide: Boolean,
    requireEncryption: Boolean,
): NovaHaloCardPlan {
    val design = novaHaloDesignCardPlan(controlsWidthDp, fontScale, buttonCount, wide, showEncryption = true)
    if (design.heightDp <= viewportHeightDp) return design.copy(fits = true)
    if (!requireEncryption) {
        val plain = novaHaloDesignCardPlan(controlsWidthDp, fontScale, buttonCount, wide, showEncryption = false)
        if (plain.heightDp <= viewportHeightDp) return plain.copy(fits = true)
    }
    val packed = novaHaloShortestLabeledPlan(
        controlsWidthDp,
        viewportHeightDp,
        fontScale,
        buttonCount,
        showEncryption = requireEncryption,
    )
    if (packed != null) return packed
    return novaHaloIconCardPlan(
        controlsWidthDp,
        viewportHeightDp,
        buttonCount,
        fontScale,
        showEncryption = requireEncryption,
    )
}

private fun novaHaloShortestLabeledPlan(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    showEncryption: Boolean,
): NovaHaloCardPlan? {
    var best: NovaHaloCardPlan? = null
    for (perRow in 1..buttonCount) {
        val candidate = novaHaloPackedPlan(controlsWidthDp, fontScale, buttonCount, perRow, showEncryption)
        val current = best
        val shorter = current == null || candidate.heightDp < current.heightDp
        if (candidate.heightDp <= viewportHeightDp && shorter) {
            best = candidate.copy(fits = true)
        }
    }
    return best
}

private fun novaHaloDesignCardPlan(
    controlsWidthDp: Float,
    fontScale: Float,
    buttonCount: Int,
    wide: Boolean,
    showEncryption: Boolean,
): NovaHaloCardPlan {
    val perRow = novaHaloButtonsPerRow(controlsWidthDp, fontScale).coerceAtLeast(1)
    val rowCount = novaHaloButtonRowCount(buttonCount, perRow)
    val designed = novaHaloDesignedButtonDp(buttonCount, wide)
    val buttonSize = novaHaloFittedButtonDp(controlsWidthDp, perRow, rowCount, buttonCount, designed)
    val cell = controlsWidthDp / perRow.toFloat()
    val labelWidth = minOf(novaHaloButtonSlotDp(fontScale), cell)
    val lines = novaHaloLabelLines(labelWidth, fontScale)
    val height = novaHaloMeasuredCardHeight(
        NovaHaloCardMetrics(
            buttonSizeDp = buttonSize,
            rows = rowCount,
            labelLines = lines,
            fontScale = fontScale,
            encryption = showEncryption,
            innerWidthDp = controlsWidthDp,
            padTopDp = NOVA_HALO_CARD_PAD_TOP_DP,
            padBottomDp = NOVA_HALO_CARD_PAD_BOTTOM_DP,
            rowGapDp = NOVA_HALO_ROW_GAP_DP,
        )
    )
    return NovaHaloCardPlan(
        heightDp = height,
        buttonSizeDp = buttonSize,
        perRow = perRow,
        showLabels = true,
        showEncryption = showEncryption,
        padTopDp = NOVA_HALO_CARD_PAD_TOP_DP,
        padBottomDp = NOVA_HALO_CARD_PAD_BOTTOM_DP,
        rowGapDp = NOVA_HALO_ROW_GAP_DP,
        labelLines = lines,
        labelWidthDp = labelWidth,
        fits = false,
    )
}

private fun novaHaloPackedPlan(
    controlsWidthDp: Float,
    fontScale: Float,
    buttonCount: Int,
    perRow: Int,
    showEncryption: Boolean,
): NovaHaloCardPlan {
    val rowCount = novaHaloButtonRowCount(buttonCount, perRow)
    val column = controlsWidthDp / perRow.coerceAtLeast(1).toFloat()
    val room = column - NOVA_HALO_ROW_GUTTER_DP
    val buttonSize = minOf(NOVA_HALO_COMPACT_BUTTON_DP, room).coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP)
    val lines = novaHaloLabelLines(room, fontScale)
    val height = if (room < NOVA_HALO_BUTTON_MIN_DP) {
        Float.POSITIVE_INFINITY
    } else {
        novaHaloMeasuredCardHeight(
            NovaHaloCardMetrics(
                buttonSizeDp = buttonSize,
                rows = rowCount,
                labelLines = lines,
                fontScale = fontScale,
                encryption = showEncryption,
                innerWidthDp = controlsWidthDp,
                padTopDp = NOVA_HALO_COMPACT_PAD_V_DP,
                padBottomDp = NOVA_HALO_COMPACT_PAD_V_DP,
                rowGapDp = NOVA_HALO_COMPACT_ROW_GAP_DP,
            )
        )
    }
    return NovaHaloCardPlan(
        heightDp = height,
        buttonSizeDp = buttonSize,
        perRow = perRow,
        showLabels = true,
        showEncryption = showEncryption,
        padTopDp = NOVA_HALO_COMPACT_PAD_V_DP,
        padBottomDp = NOVA_HALO_COMPACT_PAD_V_DP,
        rowGapDp = NOVA_HALO_COMPACT_ROW_GAP_DP,
        labelLines = lines,
        labelWidthDp = room,
        fits = false,
    )
}

private fun novaHaloIconCardPlan(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    buttonCount: Int,
    fontScale: Float,
    showEncryption: Boolean,
): NovaHaloCardPlan {
    val count = buttonCount.coerceAtLeast(1)
    val widthSize = novaHaloCompactButtonDp(controlsWidthDp, count)
    val encryption = if (showEncryption) novaHaloEncryptionBlockDp(controlsWidthDp, fontScale) else 0f
    val budget = viewportHeightDp - NOVA_HALO_COMPACT_PAD_V_DP * NOVA_HALO_BOTH_EDGES -
        NOVA_HALO_CARD_HEIGHT_SAFETY_DP - encryption
    val size = minOf(NOVA_HALO_COMPACT_BUTTON_DP, widthSize, budget).coerceAtLeast(0f)
    val height = novaHaloMeasuredCardHeight(
        NovaHaloCardMetrics(
            buttonSizeDp = size,
            rows = 1,
            labelLines = 0,
            fontScale = fontScale,
            encryption = showEncryption,
            innerWidthDp = controlsWidthDp,
            padTopDp = NOVA_HALO_COMPACT_PAD_V_DP,
            padBottomDp = NOVA_HALO_COMPACT_PAD_V_DP,
            rowGapDp = 0f,
        )
    )
    return NovaHaloCardPlan(
        heightDp = height,
        buttonSizeDp = size,
        perRow = count,
        showLabels = false,
        showEncryption = showEncryption,
        padTopDp = NOVA_HALO_COMPACT_PAD_V_DP,
        padBottomDp = NOVA_HALO_COMPACT_PAD_V_DP,
        rowGapDp = 0f,
        labelLines = 0,
        labelWidthDp = size,
        fits = size >= NOVA_HALO_MIN_USEFUL_PORTRAIT_DP && height <= viewportHeightDp,
    )
}

private fun novaHaloEmptyCardPlan(fits: Boolean): NovaHaloCardPlan = NovaHaloCardPlan(
    heightDp = 0f,
    buttonSizeDp = 0f,
    perRow = 1,
    showLabels = false,
    showEncryption = false,
    padTopDp = 0f,
    padBottomDp = 0f,
    rowGapDp = 0f,
    labelLines = 0,
    labelWidthDp = 0f,
    fits = fits,
)

private data class NovaHaloCardMetrics(
    val buttonSizeDp: Float,
    val rows: Int,
    val labelLines: Int,
    val fontScale: Float,
    val encryption: Boolean,
    val innerWidthDp: Float,
    val padTopDp: Float,
    val padBottomDp: Float,
    val rowGapDp: Float,
)

private fun novaHaloEncryptionBlockDp(innerWidthDp: Float, fontScale: Float): Float {
    val scale = novaHaloSaneFontScale(fontScale)
    val lines = novaHaloEncryptionLineCount(innerWidthDp, fontScale)
    val textHeight = lines * NOVA_HALO_ENCRYPTION_TEXT_SP * scale * NOVA_HALO_ENCRYPTION_LINE_FACTOR
    return maxOf(NOVA_HALO_ENCRYPTION_ICON_DP, textHeight) + NOVA_HALO_ENCRYPTION_GAP_DP
}

private fun novaHaloMeasuredCardHeight(metrics: NovaHaloCardMetrics): Float {
    val scale = novaHaloSaneFontScale(metrics.fontScale)
    val encryption = if (metrics.encryption) {
        novaHaloEncryptionBlockDp(metrics.innerWidthDp, metrics.fontScale)
    } else {
        0f
    }
    val label = if (metrics.labelLines > 0) {
        NOVA_HALO_LABEL_TOP_DP +
            metrics.labelLines.toFloat() * NOVA_HALO_LABEL_SP * scale * NOVA_HALO_LABEL_LINE_FACTOR
    } else {
        0f
    }
    val gaps = metrics.rowGapDp * (metrics.rows - 1).coerceAtLeast(0).toFloat()
    val rows = metrics.rows.toFloat()
    return metrics.padTopDp + encryption + (metrics.buttonSizeDp + label) * rows +
        gaps + metrics.padBottomDp + NOVA_HALO_CARD_HEIGHT_SAFETY_DP
}

private fun novaHaloDesignedButtonDp(buttonCount: Int, wide: Boolean): Float {
    val five = buttonCount >= NOVA_HALO_FIVE_BUTTONS
    return when {
        wide && five -> NOVA_HALO_BUTTON_WIDE_FIVE_DP
        wide -> NOVA_HALO_BUTTON_WIDE_DP
        five -> NOVA_HALO_BUTTON_PHONE_FIVE_DP
        else -> NOVA_HALO_BUTTON_PHONE_DP
    }
}

private fun novaHaloFittedButtonDp(
    controlsWidthDp: Float,
    perRow: Int,
    rows: Int,
    buttonCount: Int,
    designed: Float,
): Float {
    val fitted = if (rows <= 1) {
        controlsWidthDp / buttonCount.coerceAtLeast(1).toFloat() - NOVA_HALO_FIT_GUTTER_DP
    } else {
        controlsWidthDp / perRow.coerceAtLeast(1).toFloat() - NOVA_HALO_ROW_GUTTER_DP
    }
    return minOf(designed, fitted).coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP)
}

private fun novaHaloLabelLines(columnWidthDp: Float, fontScale: Float): Int {
    val scale = novaHaloSaneFontScale(fontScale)
    val width = columnWidthDp.coerceAtLeast(1f)
    val charWidth = NOVA_HALO_LABEL_CHAR_EM * NOVA_HALO_LABEL_SP * scale
    val raw = ceil(NOVA_HALO_LONGEST_LABEL_CHARS.toFloat() * charWidth / width).toInt()
    return raw.coerceIn(1, NOVA_HALO_MAX_LABEL_LINES)
}

private const val NOVA_HALO_FIVE_BUTTONS = 5
