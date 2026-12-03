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
    val density = LocalDensity.current
    Spacer(
        modifier = modifier.drawWithCache {
            val radius = with(density) { portrait.toPx() } / 2f * 1.6f
            val brush = Brush.radialGradient(
                colors = listOf(NovaHalo.Teal.copy(alpha = if (dimmed) 0.06f else 0.16f), Color.Transparent),
                center = center,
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
        modifier = modifier
            .graphicsLayer {
                // A frame reads the animated values here, so composition does not restart.
                translationX = (breath.value + progress.value) * 0f
            }
            .drawWithCache {
            val portraitRadius = with(density) { portrait.toPx() } / 2f
            val glowRadius = portraitRadius * 1.6f
            val glowBrush = Brush.radialGradient(
                colors = listOf(NovaHalo.Teal.copy(alpha = 0.20f), Color.Transparent),
                center = center,
                radius = glowRadius,
            )
            val spacing = 18.dp.toPx()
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
                        circumferencePx = (2 * PI * radius).toFloat(),
                        spacingPx = spacing,
                    )
                    if (count <= 0) return@repeat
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
            val perRow = novaHaloButtonsPerRow(maxWidth.value, LocalDensity.current.fontScale)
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
    val labelWidth = novaHaloButtonSlotDp(LocalDensity.current.fontScale).dp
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
            .widthIn(max = labelWidth)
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
            textAlign = TextAlign.Center,
            softWrap = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clearAndSetSemantics { }
        )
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
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
            identity = { availableHeight ->
                val portraitCap = novaHaloPortraitCapDp(
                    availableHeightDp = availableHeight.value,
                    naturalPortraitDp = natural.value,
                    fontScale = fontScale,
                ).dp
                NovaHaloWordmark()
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
 * Local camera behind the caller details. The card keeps its own band, so it does not cover
 * the name, classification or membership line.
 */
@Composable
fun NovaHaloOverVideo(
    buttons: List<NovaHaloButton>,
    preview: @Composable () -> Unit,
    details: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    Box(modifier = modifier.fillMaxSize()) {
        preview()
        NovaHaloCardColumn(
            buttons = buttons,
            fontScale = fontScale,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
            cardModifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            identity = { _ -> details() },
        )
    }
}

/**
 * The control card keeps its full height, so hang-up is not clipped. When the measured
 * identity and the card fit, the card sits at the bottom. When they do not, the column scrolls.
 */
@Composable
private fun NovaHaloCardColumn(
    buttons: List<NovaHaloButton>,
    fontScale: Float,
    modifier: Modifier = Modifier,
    cardModifier: Modifier = Modifier,
    identity: @Composable (availableHeight: Dp) -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (!constraints.hasBoundedHeight) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                identity(Dp.Infinity)
                NovaHaloControlCard(buttons = buttons, modifier = cardModifier)
            }
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        val viewportPx = constraints.maxHeight
        var identityPx by remember { mutableIntStateOf(0) }
        var cardPx by remember { mutableIntStateOf(0) }
        val availableForIdentity = with(density) { (viewportPx - cardPx).coerceAtLeast(0).toDp() }
        val scroll = cardPx > viewportPx || novaHaloIdentityScrolls(
            availableHeightDp = availableForIdentity.value,
            measuredContentHeightDp = with(density) { identityPx.toDp().value },
            fontScale = fontScale,
        )
        val gapPx = if (identityPx > 0 && cardPx > 0 && !scroll) {
            (viewportPx - identityPx - cardPx).coerceAtLeast(0)
        } else {
            0
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState(), enabled = scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { identityPx = it.height }
            ) {
                identity(availableForIdentity)
            }
            if (gapPx > 0) {
                Spacer(modifier = Modifier.height(with(density) { gapPx.toDp() }))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { cardPx = it.height }
            ) {
                NovaHaloControlCard(buttons = buttons, modifier = cardModifier)
            }
        }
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
        if (!maxHeight.value.isFinite()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        var measuredHeightPx by remember { mutableIntStateOf(0) }
        val measuredDp = with(density) { measuredHeightPx.toDp().value }
        val scroll = novaHaloIdentityScrolls(
            availableHeightDp = maxHeight.value,
            measuredContentHeightDp = measuredDp,
            fontScale = fontScale,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(maxHeight)
                .verticalScroll(rememberScrollState(), enabled = scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (centerWhenShort && !scroll) Modifier.heightIn(min = maxHeight) else Modifier),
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

/**
 * Shows [content] at its measured height. When that height does not fit the space the parent
 * actually gives, or [heightCap] when that is tighter, the block scrolls instead of clipping.
 */
@Composable
internal fun NovaHaloReachableColumn(
    fontScale: Float,
    modifier: Modifier = Modifier,
    heightCap: Dp = Dp.Unspecified,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val parentDp = if (constraints.hasBoundedHeight) maxHeight.value else Float.POSITIVE_INFINITY
        val requested = if (heightCap != Dp.Unspecified && heightCap.value.isFinite()) heightCap.value else parentDp
        val viewportDp = minOf(parentDp, requested).let { candidate ->
            if (candidate.isFinite() && candidate > 0f) candidate else LocalConfiguration.current.screenHeightDp.toFloat()
        }
        var contentPx by remember { mutableIntStateOf(0) }
        val contentDp = with(density) { contentPx.toDp().value }
        val scroll = novaHaloIdentityScrolls(
            availableHeightDp = viewportDp,
            measuredContentHeightDp = contentDp,
            fontScale = fontScale,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = viewportDp.dp)
                .verticalScroll(rememberScrollState(), enabled = scroll)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { contentPx = it.height }
            ) {
                content()
            }
        }
    }
}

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
        val portraitCap = novaHaloPortraitCapDp(
            availableHeightDp = maxHeight.value,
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

/** Upper bound for the ASCII rings. A large display would otherwise draw hundreds of glyphs per frame. */
internal const val NOVA_HALO_MAX_GLYPHS_PER_RING = 36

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
    val fromHeight = (availableHeightDp - NOVA_HALO_PORTRAIT_TEXT_RESERVE_DP * scale) / 1.7f
    val capped = if (fromHeight.isFinite()) fromHeight else naturalPortraitDp
    val floor = minOf(NOVA_HALO_PORTRAIT_MIN_DP, naturalPortraitDp)
    return naturalPortraitDp.coerceAtMost(capped).coerceAtLeast(floor)
}

fun novaHaloGlyphCount(circumferencePx: Float, spacingPx: Float): Int {
    if (circumferencePx <= 0f || spacingPx <= 0f) return 0
    return (circumferencePx / spacingPx).toInt().coerceIn(12, NOVA_HALO_MAX_GLYPHS_PER_RING)
}
