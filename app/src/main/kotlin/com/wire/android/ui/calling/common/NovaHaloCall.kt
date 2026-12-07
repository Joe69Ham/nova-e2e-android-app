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

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import android.database.ContentObserver
import android.graphics.Paint as AndroidPaint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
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
import kotlin.math.roundToInt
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
    val Veil = Color(0xFF0A0C0F)
    val OpaqueCard = Color(0xFF1A1D22)
    val CardFill = Veil.copy(alpha = 0.45f)

    /**
     * Video/group bar on Android: iOS darkens with material blur, Android cannot blur the camera surface and
     * the bar may sit on the light sheet. 0.62 keeps the labels at about 5:1 even over white (Vorgaben: text
     * at least 4.5:1); 0.45 would give 2.8:1 there.
     */
    val VideoBarFill = Veil.copy(alpha = 0.62f)
    val CardBorder = Color.White.copy(alpha = 0.18f)
    val CardBorderStrong = Color.White.copy(alpha = 0.55f)
    val NeutralButton = Color.White.copy(alpha = 0.40f)
    val NeutralBorder = Color.White.copy(alpha = 0.20f)
    val AcceptBlue = Color(0xFF3A7BFF)
    val CameraVeil = Veil.copy(alpha = 0.35f)
    val TextPrimary = Color(0xFFF2F4F6)
    val TextSecondary = Color(0xFFB3BAC3)
    val ActiveIcon = Color(0xFF14181E)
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
            // The card line is the one TalkBack source. The picture stays visual only.
            contentDescription = null,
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
    diameter: Dp? = null,
    drawInitials: Boolean = true,
    allowProfilePicture: Boolean = true,
) {
    val config = LocalConfiguration.current
    val wide = isCallWideLayout()
    var portrait = diameter ?: (config.screenWidthDp.dp * NovaHalo.PORTRAIT_FRACTION)
    if (diameter == null && wide) portrait = min(portrait, NovaHalo.PortraitMaxWide)
    if (maxSize != Dp.Unspecified) portrait = min(portrait, maxSize)
    // Observers for the system animation scales belong only on a ringing portrait.
    val animate = if (phase == NovaHaloPhase.Ringing) {
        novaHaloRingAnimates(phase, rememberSystemAnimationsEnabled())
    } else {
        false
    }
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
        // A set camera status passes allowProfilePicture false, so this does not load the contact photo.
        val painter = rememberCallAvatarPainter(
            avatarAsset = avatarAsset.takeIf { allowProfilePicture },
            showPictureInPreview = showPictureInPreview && allowProfilePicture,
        )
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

/** Breathing glow (±6%, 1.4 s) and three offset dot rings (1.2 s each, fainter outward). */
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
            val dotRadius = NOVA_HALO_RING_DOT_DP.dp.toPx()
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
                    val dotColor = NovaHalo.Teal.copy(alpha = alpha)
                    for (index in 0 until count) {
                        val dirX = vectors.cos[index] * cosTurn - vectors.sin[index] * sinTurn
                        val dirY = vectors.sin[index] * cosTurn + vectors.cos[index] * sinTurn
                        drawCircle(
                            color = dotColor,
                            radius = dotRadius,
                            center = Offset(center.x + radius * dirX, center.y + radius * dirY),
                        )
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
    compactIdentity: Boolean = false,
) {
    // A short window uses the phone line heights, which match the reserved identity floor.
    val wide = isCallWideLayout() && !compactIdentity
    val lines = if (compactIdentity) 1 else 2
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
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { heading() }
            )
            nameTrailing()
        }
        Box(
            modifier = Modifier
                .padding(top = NOVA_HALO_NAME_TO_ACCENT_DP.dp)
                .size(width = NOVA_HALO_ACCENT_WIDTH_DP.dp, height = NOVA_HALO_ACCENT_HEIGHT_DP.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(NovaHalo.Teal)
        )
        if (!status.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = NOVA_HALO_ACCENT_TO_STATUS_DP.dp)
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
                    lineHeight = if (compactIdentity) NOVA_HALO_STATUS_LINE_DP.sp else TextUnit.Unspecified,
                    textAlign = TextAlign.Center,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Where the call backdrop sits, so the card can blur the same pixels. */
internal data class NovaHaloStageFrame(
    val width: Dp,
    val height: Dp,
    val inWindow: Offset,
)

internal val LocalNovaHaloStageFrame = compositionLocalOf<NovaHaloStageFrame?> { null }

@Composable
private fun rememberNovaHaloGlassFlags(): NovaHaloGlassFlags {
    // Layoutlib cannot apply RenderEffect. Snapshots keep the translucent veil.
    if (LocalInspectionMode.current) {
        return NovaHaloGlassFlags(opaque = false, blur = false, highContrast = false)
    }
    val apiAtLeast31 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    return novaHaloGlassFlags(
        apiAtLeast31 = apiAtLeast31,
        animationsEnabled = rememberSystemAnimationsEnabled(),
        windowBlursEnabled = rememberNovaHaloWindowBlursEnabled(apiAtLeast31),
        highContrast = rememberNovaHaloHighContrast(),
    )
}

@Composable
private fun rememberNovaHaloWindowBlursEnabled(apiAtLeast31: Boolean): Boolean {
    if (!apiAtLeast31) return false
    val resolver = LocalContext.current.contentResolver
    var enabled by remember {
        mutableStateOf(Settings.Global.getInt(resolver, NOVA_HALO_DISABLE_WINDOW_BLURS, 0) == 0)
    }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = Settings.Global.getInt(resolver, NOVA_HALO_DISABLE_WINDOW_BLURS, 0) == 0
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(NOVA_HALO_DISABLE_WINDOW_BLURS),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

@Composable
private fun rememberNovaHaloHighContrast(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var enabled by remember {
        mutableStateOf(Settings.Secure.getInt(resolver, NOVA_HALO_HIGH_TEXT_CONTRAST, 0) == 1)
    }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = Settings.Secure.getInt(resolver, NOVA_HALO_HIGH_TEXT_CONTRAST, 0) == 1
            }
        }
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(NOVA_HALO_HIGH_TEXT_CONTRAST),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

@Composable
private fun NovaHaloBlurredBackdrop(modifier: Modifier) {
    val frame = LocalNovaHaloStageFrame.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier = modifier.onGloballyPositioned { origin = it.positionInWindow() }
    ) {
        val layer = if (frame == null) {
            Modifier.matchParentSize()
        } else {
            val dx = (origin.x - frame.inWindow.x).roundToInt()
            val dy = (origin.y - frame.inWindow.y).roundToInt()
            Modifier
                .requiredSize(frame.width, frame.height)
                .offset { IntOffset(-dx, -dy) }
        }
        Box(
            modifier = layer.blur(
                radius = NOVA_HALO_BLUR_RADIUS_DP.dp,
                edgeTreatment = BlurredEdgeTreatment.Unbounded,
            )
        ) {
            NovaHaloBackdrop()
        }
    }
}

private fun Modifier.novaHaloCardShadow(): Modifier = drawBehind {
    val corner = NOVA_HALO_CARD_RADIUS_DP.dp.toPx()
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.TRANSPARENT
        setShadowLayer(
            NOVA_HALO_SHADOW_RADIUS_DP.dp.toPx(),
            0f,
            NOVA_HALO_SHADOW_OFFSET_Y_DP.dp.toPx(),
            Color.Black.copy(alpha = NOVA_HALO_SHADOW_ALPHA).toArgb(),
        )
    }
    drawContext.canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, corner, corner, paint)
}

private fun Modifier.novaHaloGloss(): Modifier = drawWithCache {
    val glossHeight = size.height * NOVA_HALO_GLOSS_FRACTION
    val brush = Brush.verticalGradient(
        colors = listOf(Color.White.copy(alpha = NOVA_HALO_GLOSS_ALPHA), Color.Transparent),
        startY = 0f,
        endY = glossHeight,
    )
    onDrawBehind {
        drawRect(brush = brush, size = Size(size.width, glossHeight))
    }
}

/**
 * Glass card. One row. The gap shrinks to 4 dp, then the circles shrink to 48 dp.
 * Below that the labels hide and the horizontal insets shrink. The row does not scroll.
 * [blurBackdrop] is false over a camera surface: Compose cannot sample that surface,
 * and a second preview must not be started just to blur it.
 */
@Composable
private fun NovaHaloControlCard(
    buttons: List<NovaHaloButton>,
    plan: NovaHaloCardPlan,
    modifier: Modifier = Modifier,
    blurBackdrop: Boolean = true,
) {
    val wide = isCallWideLayout()
    val glass = rememberNovaHaloGlassFlags()
    val shape = RoundedCornerShape(NOVA_HALO_CARD_RADIUS_DP.dp)
    val borderColor = if (glass.highContrast) NovaHalo.CardBorderStrong else NovaHalo.CardBorder
    val fill = if (glass.opaque) NovaHalo.OpaqueCard else NovaHalo.CardFill
    Box(
        modifier = modifier
            .widthIn(max = if (wide) NOVA_HALO_CARD_MAX_WIDTH_DP.dp else Dp.Unspecified)
            .fillMaxWidth()
            .graphicsLayer { clip = false }
            .novaHaloCardShadow()
    ) {
        Box(modifier = Modifier.matchParentSize().clip(shape)) {
            if (glass.blur && blurBackdrop) {
                // matchParentSize exists only on BoxScope. This box is that scope.
                NovaHaloBlurredBackdrop(modifier = Modifier.matchParentSize())
            }
            Box(modifier = Modifier.matchParentSize().background(fill).novaHaloGloss())
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clip(shape)
                .border(1.dp, borderColor, shape)
                .padding(
                    top = plan.padTopDp.dp,
                    bottom = plan.padBottomDp.dp,
                    start = plan.cardPadHDp.dp,
                    end = plan.cardPadHDp.dp,
                )
        ) {
            if (plan.showEncryption) {
                NovaHaloEncryptionLine()
                Spacer(modifier = Modifier.height(NOVA_HALO_ENCRYPTION_GAP_DP.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (plan.scrolls) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(plan.gapDp.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.Top,
            ) {
                buttons.forEach { button ->
                    val primary = button.style == NovaHaloButtonStyle.Accept ||
                        button.style == NovaHaloButtonStyle.Danger
                    NovaHaloRoundButton(
                        button = button,
                        size = (if (primary) plan.primarySizeDp else plan.buttonSizeDp).dp,
                        showLabel = plan.showLabels,
                        labelLines = plan.labelLines,
                        glass = glass,
                    )
                }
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
        val count = buttons.size
        val row = novaHaloCompactRow(boxMaxWidth.value, count)
        val glass = rememberNovaHaloGlassFlags()
        Row(
            modifier = if (row.scrolls) {
                Modifier.horizontalScroll(rememberScrollState())
            } else {
                Modifier.fillMaxWidth()
            },
            horizontalArrangement = Arrangement.spacedBy(row.gapDp.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            buttons.forEach { button ->
                NovaHaloRoundButton(
                    button = button,
                    size = row.buttonDp.dp,
                    showLabel = false,
                    labelLines = 0,
                    glass = glass,
                )
            }
        }
    }
}

/** One line, centred; the font shrinks step by step to [NOVA_HALO_BAR_LABEL_MIN_SP] before it would wrap a word. */
@Composable
private fun NovaHaloFittedLabel(text: String, maxWidth: Dp) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val maxPx = with(density) { maxWidth.roundToPx() }
    val fontSp = remember(text, maxPx, density) {
        var sp = NOVA_HALO_LABEL_SP
        while (sp > NOVA_HALO_BAR_LABEL_MIN_SP &&
            measurer.measure(text, TextStyle(fontSize = sp.sp), maxLines = 1, softWrap = false).size.width > maxPx
        ) {
            sp -= NOVA_HALO_BAR_LABEL_STEP_SP
        }
        sp.coerceAtLeast(NOVA_HALO_BAR_LABEL_MIN_SP)
    }
    Text(
        text = text,
        color = NovaHalo.TextPrimary,
        fontSize = fontSp.sp,
        lineHeight = (fontSp * NOVA_HALO_LABEL_LINE_FACTOR).sp,
        textAlign = TextAlign.Center,
        softWrap = false,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .width(maxWidth)
            .padding(top = NOVA_HALO_LABEL_TOP_DP.dp)
            .clearAndSetSemantics { }
    )
}

/**
 * Ongoing video and group calls: the buttons sit in the Design D glass card, like the ringing card
 * (radius 28, border, veil, gloss, shadow; no blur, because Compose cannot sample the camera surface).
 * Same horizontal insets as the ringing card, 16 dp inside, at most 560 dp wide on tablets, centred.
 * No E2E line here: in a running video call it is in the header. Labels under the circles.
 * The row does not scroll: the gap shrinks to 4 dp, then the circles to 48 dp; reactions go first when a
 * narrow window cannot hold all circles that way, and only then the card inset shrinks and the labels hide
 * ([novaHaloVideoBarLayout]).
 */
@Composable
internal fun NovaHaloFixedControlRow(
    buttons: List<NovaHaloButton>,
    modifier: Modifier = Modifier,
    /** An extra button (reactions), left out first when the row cannot hold all circles at 48 dp with 4 dp gaps. */
    droppableWhenNarrow: NovaHaloButton? = null,
    /** Called while [droppableWhenNarrow] is left out, e.g. to close the panel it toggles. */
    onDroppableHidden: () -> Unit = {},
) {
    val glass = rememberNovaHaloGlassFlags()
    val wide = isCallWideLayout()
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = NOVA_HALO_VIDEO_PAD_TOP_DP.dp, bottom = NOVA_HALO_VIDEO_PAD_BOTTOM_DP.dp),
        contentAlignment = Alignment.Center,
    ) {
        val droppable = droppableWhenNarrow?.takeIf { it in buttons }
        // Reactions go first, before the card inset shrinks or the labels are hidden.
        val bar = novaHaloVideoBarLayout(
            windowWidthDp = maxWidth.value,
            buttonCount = buttons.size,
            hasDroppable = droppable != null,
            wide = wide,
        )
        val dropped = droppable != null && bar.droppedExtra
        val shown = droppable?.takeIf { dropped }?.let { buttons - it } ?: buttons
        if (dropped) SideEffect { onDroppableHidden() }
        val density = LocalDensity.current
        // Whole-pixel slots that add up to the row, so rounding never pushes two circles together.
        val slotsPx = with(density) {
            val outerPx = bar.outerInsetDp.dp.roundToPx()
            val padPx = bar.cardPadHDp.dp.roundToPx()
            val columnPx = (constraints.maxWidth - 2 * outerPx).coerceAtLeast(0)
            val cardPx = if (wide) minOf(columnPx, NOVA_HALO_CARD_MAX_WIDTH_DP.dp.roundToPx()) else columnPx
            novaHaloSlotWidthsPx((cardPx - 2 * padPx).coerceAtLeast(0), shown.size)
        }
        val circlePx = novaHaloSlotCirclePx(slotsPx.minOrNull() ?: 0, density.density)
        val circle = with(density) { circlePx.toDp() }
        val shape = RoundedCornerShape(NOVA_HALO_CARD_RADIUS_DP.dp)
        val borderColor = if (glass.highContrast) NovaHalo.CardBorderStrong else NovaHalo.CardBorder
        val fill = if (glass.opaque) NovaHalo.OpaqueCard else NovaHalo.VideoBarFill
        Box(
            modifier = Modifier
                .padding(horizontal = bar.outerInsetDp.dp)
                .widthIn(max = if (wide) NOVA_HALO_CARD_MAX_WIDTH_DP.dp else Dp.Unspecified)
                .fillMaxWidth()
                .graphicsLayer { clip = false }
                .novaHaloCardShadow()
        ) {
            Box(modifier = Modifier.matchParentSize().clip(shape).background(fill).novaHaloGloss())
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .border(1.dp, borderColor, shape)
                    .padding(
                        horizontal = bar.cardPadHDp.dp,
                        vertical = NOVA_HALO_COMPACT_PAD_V_DP.dp,
                    ),
                // Every button gets an equal slot (circle centred, label may use the slot), so no extra gaps.
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Top,
            ) {
                shown.forEachIndexed { index, button ->
                    NovaHaloRoundButton(
                        button = button,
                        size = circle,
                        showLabel = !bar.hideLabels,
                        // One line in the slot; the font shrinks before a word would break ("Reaktionen").
                        labelLines = 1,
                        glass = glass,
                        dimOnlyCircleWhenDisabled = true,
                        slotWidth = with(density) { slotsPx[index].toDp() },
                    )
                }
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
    labelLines: Int,
    glass: NovaHaloGlassFlags,
    /** Video/group bar: a disabled button dims only its circle, so the label keeps 4.5:1. Elsewhere unchanged. */
    dimOnlyCircleWhenDisabled: Boolean = false,
    /**
     * Video/group bar: the label may use the whole slot instead of the circle width, on one line; its font
     * shrinks (down to [NOVA_HALO_BAR_LABEL_MIN_SP]) rather than breaking a word. Null keeps the card behaviour.
     */
    slotWidth: Dp? = null,
) {
    val disabledAlpha = if (button.enabled) 1f else NOVA_HALO_DISABLED_ALPHA
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = if (pressed && !glass.opaque) NOVA_HALO_PRESS_ALPHA else 0f
    val strongAlpha = if (glass.opaque) 1f else (NOVA_HALO_STRONG_BUTTON_ALPHA + press).coerceAtMost(1f)
    val neutralAlpha = (NOVA_HALO_NEUTRAL_BUTTON_ALPHA + press).coerceAtMost(1f)
    val fill = when (button.style) {
        NovaHaloButtonStyle.Neutral -> if (glass.opaque) NovaHalo.OpaqueCard else Color.White.copy(alpha = neutralAlpha)
        NovaHaloButtonStyle.Active -> Color.White
        NovaHaloButtonStyle.Accept -> NovaHalo.AcceptBlue.copy(alpha = strongAlpha)
        NovaHaloButtonStyle.Danger -> NovaHalo.Red.copy(alpha = strongAlpha)
    }
    val veil = if (glass.opaque) Color.Transparent else NovaHalo.Veil.copy(alpha = NOVA_HALO_BUTTON_VEIL_ALPHA)
    val iconTint = if (button.style == NovaHaloButtonStyle.Active) NovaHalo.ActiveIcon else Color.White
    val borderColor = if (glass.highContrast) NovaHalo.CardBorderStrong else NovaHalo.NeutralBorder
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(slotWidth?.coerceAtLeast(size) ?: size)
            .alpha(if (dimOnlyCircleWhenDisabled) 1f else disabledAlpha)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = button.enabled,
                role = Role.Button,
                onClick = button.onClick,
            )
            .semantics {
                contentDescription = button.contentDescription
                role = Role.Button
                button.stateDescription?.let { this.stateDescription = it }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                // Follows the measured column. requiredSize would draw past the click target.
                .size(size)
                .alpha(if (dimOnlyCircleWhenDisabled) disabledAlpha else 1f)
                .clip(CircleShape)
                .background(veil)
                .background(fill)
                .border(1.dp, borderColor, CircleShape)
                .novaHaloGloss()
        ) {
            Icon(
                painter = painterResource(id = button.icon),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(size * NOVA_HALO_ICON_FRACTION)
            )
        }
        if (showLabel && slotWidth != null) {
            NovaHaloFittedLabel(text = button.label, maxWidth = slotWidth.coerceAtLeast(size))
        } else if (showLabel) {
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
 * Audio screen, and the outgoing video screen before the call connects.
 * The circle center sits at 36% of this view. The card is pinned to the bottom.
 * [backdrop] is the full-bleed layer behind the circle. The default is the Design D gradient.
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
    allowProfilePicture: Boolean = true,
    topStart: @Composable () -> Unit = {},
    nameTrailing: @Composable RowScope.() -> Unit = {},
    belowTitle: @Composable () -> Unit = {},
    backdrop: @Composable () -> Unit = { NovaHaloBackdrop() },
    blurBackdrop: Boolean = true,
) {
    var stageInWindow by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { stageInWindow = it.positionInWindow() }
    ) {
        CompositionLocalProvider(
            LocalNovaHaloStageFrame provides NovaHaloStageFrame(maxWidth, maxHeight, stageInWindow)
        ) {
            backdrop()
            NovaHaloAnchoredIdentity(
                name = name,
                status = status,
                avatarAsset = avatarAsset,
                accentId = accentId,
                phase = phase,
                buttons = buttons,
                statusColor = statusColor,
                liveDot = liveDot,
                showPictureInPreview = showPictureInPreview,
                allowProfilePicture = allowProfilePicture,
                nameTrailing = nameTrailing,
                belowTitle = belowTitle,
                blurBackdrop = blurBackdrop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .align(Alignment.TopStart)
            ) {
                topStart()
            }
        }
    }
}

/**
 * Status-bar height above this stage. [WindowInsets.statusBars] can already have been
 * consumed; this still reports the bar. The getter is composable, so the opt-in stays here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun novaHaloStatusBarTopPx(density: Density): Int =
    WindowInsets.statusBarsIgnoringVisibility.getTop(density)

/**
 * Circle, name and card in one view.
 * [viewHeight] and [topInset] are set when this box is only the area above the ongoing
 * sheet. The 36% is taken from the window: this view is the area under the status bar,
 * and the status-bar height shifts the center up inside that view.
 */
@Composable
internal fun NovaHaloAnchoredIdentity(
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
    allowProfilePicture: Boolean = true,
    nameTrailing: @Composable RowScope.() -> Unit = {},
    belowTitle: @Composable () -> Unit = {},
    viewHeight: Dp? = null,
    topInset: Dp = 0.dp,
    drawCard: Boolean = true,
    blurBackdrop: Boolean = true,
) {
    val wide = isCallWideLayout()
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topOffsetPx = novaHaloStatusBarTopPx(density)
    // Ongoing audio already sits under the call top bar, so do not pad for the status bar again.
    val wordmarkTop = if (viewHeight == null) statusBar else 0.dp
    val cardBottom = if (viewHeight == null) {
        navigationBar + NOVA_HALO_STAGE_BOTTOM_INSET_DP.dp
    } else {
        0.dp
    }
    // Guest, external, classification and CBR stay in every variant. Only the name
    // drops to one line, and only after the circle has shrunk or been omitted.
    val titleBlock: @Composable (Boolean) -> Unit = { compact ->
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            NovaHaloTitle(
                name = name,
                status = status,
                statusColor = statusColor,
                liveDot = liveDot,
                nameTrailing = nameTrailing,
                compactIdentity = compact,
            )
            belowTitle()
        }
    }
    SubcomposeLayout(modifier) { constraints ->
        val boxWidth = constraints.maxWidth
        val boxHeight = constraints.maxHeight
        val viewHeightPx = viewHeight?.roundToPx() ?: boxHeight
        val topInsetPx = topInset.roundToPx()
        val wordmarkTopPx = wordmarkTop.roundToPx()
        val cardBottomPx = cardBottom.roundToPx()
        val windowWidthDp = with(this) { boxWidth.toDp().value }
        val chrome = novaHaloButtonChrome(
            windowWidthDp = windowWidthDp,
            buttonCount = buttons.size,
            primaryCount = novaHaloPrimaryCount(buttons),
            wide = wide,
        )
        val sideInsetPx = chrome.outerInsetDp.dp.roundToPx()
        val titleMaxWidth = (boxWidth - sideInsetPx * 2).coerceAtLeast(0)
        val cardWidthDp = chrome.contentWidthDp + NOVA_HALO_BOTH_EDGES * chrome.cardPadHDp
        val cardMaxPx = cardWidthDp.dp.roundToPx().coerceIn(0, boxWidth)
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val wordmark = subcompose("wordmark") { NovaHaloWordmark() }
            .first()
            .measure(loose.copy(maxWidth = boxWidth))
        // A bare belowTitle can emit no node. The column keeps a measurable placeable.
        val security = subcompose("security") {
            Column(Modifier.fillMaxWidth()) { belowTitle() }
        }.first().measure(loose.copy(maxWidth = titleMaxWidth))
        val securityDp = with(this) { security.height.toDp().value }
        val title = subcompose("title") { titleBlock(false) }
            .first()
            .measure(loose.copy(maxWidth = titleMaxWidth))
        val controlsWidth = chrome.contentWidthDp
        val cardViewport = novaHaloCardViewportDp(
            viewHeightDp = with(this) { viewHeightPx.toDp().value },
            topChromeDp = with(this) { (topInsetPx + wordmarkTopPx).toDp().value },
            bottomChromeDp = with(this) { cardBottomPx.toDp().value },
            wordmarkDp = with(this) { wordmark.height.toDp().value },
            fontScale = fontScale,
            extraReserveDp = securityDp,
        )
        val encryptedPlan = novaHaloResolveCard(
            controlsWidthDp = controlsWidth,
            viewportHeightDp = cardViewport,
            fontScale = fontScale,
            buttonCount = buttons.size,
            requireEncryption = drawCard,
            primaryCount = novaHaloPrimaryCount(buttons),
            cardPadHDp = chrome.cardPadHDp,
            forceHideLabels = chrome.fit.hideLabels,
        )
        // A budget of 0 still drops the encryption line. The security block already used that room.
        val plan = if (drawCard && encryptedPlan.heightDp > cardViewport) {
            val plainPlan = novaHaloResolveCard(
                controlsWidthDp = controlsWidth,
                viewportHeightDp = cardViewport,
                fontScale = fontScale,
                buttonCount = buttons.size,
                requireEncryption = false,
                primaryCount = novaHaloPrimaryCount(buttons),
                cardPadHDp = chrome.cardPadHDp,
                forceHideLabels = chrome.fit.hideLabels,
            )
            if (plainPlan.heightDp < encryptedPlan.heightDp) plainPlan else encryptedPlan
        } else {
            encryptedPlan
        }
        val card = if (drawCard && buttons.isNotEmpty()) {
            subcompose("card") {
                NovaHaloControlCard(buttons = buttons, plan = plan, blurBackdrop = blurBackdrop)
            }.first().measure(loose.copy(maxWidth = cardMaxPx))
        } else {
            null
        }
        val cardHeightPx = card?.height ?: 0
        val viewHeightDp = with(this) { viewHeightPx.toDp().value }
        val cardTopInView = with(this) { (topInsetPx + boxHeight - cardBottomPx - cardHeightPx).toDp().value }
        val topLimitInView = with(this) { (topInsetPx + wordmarkTopPx + wordmark.height).toDp().value }
        val centerPx = novaHaloCircleCenterPx(
            stageHeightPx = viewHeightPx,
            topOffsetPx = topOffsetPx,
        )
        val fullDp = with(this) { title.height.toDp().value }
        var placed = novaHaloPlaceCircle(
            viewWidthDp = windowWidthDp,
            viewHeightDp = viewHeightDp,
            wide = wide,
            textBelowCircleDp = fullDp,
            cardTopDp = cardTopInView,
            topLimitDp = topLimitInView,
            wantedCenterDp = with(this) { centerPx.toDp().value },
        )
        var shownTitle = title
        // Circle first. Only then the one-line name. The security block stays in both.
        if (novaHaloChooseIdentity(fullDp, fullDp, securityDp, placed.textLimitDp).compactName) {
            val compactTitle = subcompose("title-compact") { titleBlock(true) }
                .first()
                .measure(loose.copy(maxWidth = titleMaxWidth))
            val compactDp = with(this) { compactTitle.height.toDp().value }
            val refit = novaHaloPlaceCircle(
                viewWidthDp = windowWidthDp,
                viewHeightDp = viewHeightDp,
                wide = wide,
                textBelowCircleDp = compactDp,
                cardTopDp = cardTopInView,
                topLimitDp = topLimitInView,
                wantedCenterDp = with(this) { centerPx.toDp().value },
            )
            if (novaHaloChooseIdentity(fullDp, compactDp, securityDp, refit.textLimitDp).compactName) {
                placed = refit
                shownTitle = compactTitle
            }
        }
        val diameterPx = placed.diameterDp.dp.roundToPx()
        val portrait = if (diameterPx > 0) {
            subcompose("portrait") {
                NovaHaloPortrait(
                    name = name,
                    avatarAsset = avatarAsset,
                    accentId = accentId,
                    phase = phase,
                    showPictureInPreview = showPictureInPreview,
                    allowProfilePicture = allowProfilePicture,
                    diameter = placed.diameterDp.dp,
                )
            }.first().measure(loose)
        } else {
            null
        }
        val centerInBox = placed.centerYDp.dp.roundToPx() - topInsetPx
        // A card taller than the view keeps its bottom on screen, so the buttons stay tappable.
        val cardY = boxHeight - cardBottomPx - cardHeightPx
        val preferredNameTop = centerInBox + diameterPx / 2 + NOVA_HALO_CIRCLE_TO_NAME_DP.dp.roundToPx()
        // Never above the wordmark: on a very low window with large text the title gets the room between
        // wordmark and card and scrolls inside it, so name and security lines stay reachable.
        val titleTopLimit = wordmarkTopPx + wordmark.height + NOVA_HALO_TITLE_BELOW_WORDMARK_DP.dp.roundToPx()
        val titleRoom = cardY - NOVA_HALO_STATUS_TO_CARD_DP.dp.roundToPx() - titleTopLimit
        if (titleRoom > 0 && shownTitle.height > titleRoom) {
            shownTitle = subcompose("title-scroll") {
                Box(modifier = Modifier.verticalScroll(rememberScrollState())) { titleBlock(true) }
            }.first().measure(loose.copy(maxWidth = titleMaxWidth, maxHeight = titleRoom))
        }
        // Security is the bottom of the title. Keep that bottom 16 dp above the card.
        val nameTop = with(this) {
            novaHaloIdentityNameTopDp(
                preferredNameTopDp = preferredNameTop.toDp().value,
                titleHeightDp = shownTitle.height.toDp().value,
                cardTopDp = cardY.toDp().value,
            ).dp.roundToPx()
        }.coerceAtLeast(titleTopLimit)
        val circleBottom = centerInBox + diameterPx / 2
        layout(boxWidth, boxHeight) {
            val wordmarkX = (boxWidth - wordmark.width) / 2
            wordmark.place(wordmarkX, wordmarkTopPx)
            portrait?.takeIf { circleBottom <= nameTop }?.let { picture ->
                val pictureX = (boxWidth - picture.width) / 2
                val pictureY = centerInBox - picture.height / 2
                picture.place(pictureX, pictureY)
            }
            val titleX = (boxWidth - shownTitle.width) / 2
            shownTitle.place(titleX, nameTop)
            card?.let { controlCard ->
                val cardX = (boxWidth - controlCard.width) / 2
                controlCard.place(cardX, cardY)
            }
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
            requireEncryption = requireEncryption,
            primaryCount = novaHaloPrimaryCount(buttons),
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
    requireEncryption: Boolean = false,
    cardPadHDp: Float = NOVA_HALO_CARD_PAD_H_DP,
    forceHideLabels: Boolean = false,
) {
    val fontScale = LocalDensity.current.fontScale
    val wide = isCallWideLayout()
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val boxMaxWidth = maxWidth
        val column = boxMaxWidth.value
        val card = if (wide) minOf(column, NOVA_HALO_CARD_MAX_WIDTH_DP) else column
        val controlsWidth = (card - NOVA_HALO_BOTH_EDGES * cardPadHDp).coerceAtLeast(0f)
        val plan = novaHaloResolveCard(
            controlsWidthDp = controlsWidth,
            viewportHeightDp = availableHeightDp,
            fontScale = fontScale,
            buttonCount = buttons.size,
            requireEncryption = requireEncryption,
            primaryCount = novaHaloPrimaryCount(buttons),
            cardPadHDp = cardPadHDp,
            forceHideLabels = forceHideLabels,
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
    label = stringResource(
        when {
            !muteLabel -> R.string.calling_halo_microphone
            isMuted -> R.string.calling_halo_unmute
            else -> R.string.calling_halo_mute
        }
    ),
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

/**
 * Whether the self video tile shows its own camera switch. A 1:1 video call has "Switch" in the button row
 * (Joe 06.12.), so its tile does not; group calls keep the switch on the tile as at 58761.
 */
val LocalNovaSelfTileSwitch = androidx.compose.runtime.staticCompositionLocalOf { true }

@Composable
fun novaHaloSwitchButton(enabled: Boolean, onClick: () -> Unit): NovaHaloButton = NovaHaloButton(
    icon = R.drawable.ic_flip_camera,
    label = stringResource(R.string.calling_halo_switch),
    contentDescription = stringResource(R.string.calling_halo_switch),
    style = NovaHaloButtonStyle.Neutral,
    onClick = onClick,
    enabled = enabled,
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

/**
 * Active audio: the same circle rule as the ringing screen.
 * [viewHeight] is the whole call view. [topInset] is how far this box sits below the top of that view.
 * The sheet under this box is the card, so the status stays 16 dp above the box bottom.
 */
@Composable
fun NovaHaloActiveIdentity(
    name: String,
    status: String?,
    liveDot: Boolean,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    modifier: Modifier = Modifier,
    statusColor: Color = if (liveDot) NovaHalo.Teal else NovaHalo.TextSecondary,
    viewHeight: Dp? = null,
    topInset: Dp = 0.dp,
) {
    // No card here. The ongoing sheet is the card, and this box ends where that sheet starts.
    NovaHaloAnchoredIdentity(
        name = name,
        status = status,
        avatarAsset = avatarAsset,
        accentId = accentId,
        phase = NovaHaloPhase.Active,
        buttons = emptyList(),
        modifier = modifier.fillMaxSize(),
        statusColor = statusColor,
        liveDot = liveDot,
        viewHeight = viewHeight,
        topInset = topInset,
        drawCard = false,
    )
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

internal const val NOVA_HALO_CARD_PAD_H_DP = 16f

/** Card inset once labels are hidden and 48 dp buttons still do not fit. */
internal const val NOVA_HALO_CARD_PAD_H_MIN_DP = 8f

internal const val NOVA_HALO_CARD_PAD_TOP_DP = 16f

internal const val NOVA_HALO_CARD_PAD_BOTTOM_DP = 18f

internal const val NOVA_HALO_CARD_MAX_WIDTH_DP = 560f

internal const val NOVA_HALO_CARD_RADIUS_DP = 28f

internal const val NOVA_HALO_SHADOW_RADIUS_DP = 20f

internal const val NOVA_HALO_SHADOW_OFFSET_Y_DP = 8f

internal const val NOVA_HALO_SHADOW_ALPHA = 0.25f

internal const val NOVA_HALO_GLOSS_ALPHA = 0.12f

internal const val NOVA_HALO_GLOSS_FRACTION = 0.35f

/** Frost radius for Modifier.blur. The shadow uses the same 20 dp number for a different job. */
internal const val NOVA_HALO_BLUR_RADIUS_DP = 20f

internal const val NOVA_HALO_STRONG_BUTTON_ALPHA = 0.70f

internal const val NOVA_HALO_NEUTRAL_BUTTON_ALPHA = 0.40f

internal const val NOVA_HALO_BUTTON_VEIL_ALPHA = 0.40f

internal const val NOVA_HALO_PRESS_ALPHA = 0.12f

internal const val NOVA_HALO_DISABLED_ALPHA = 0.4f

internal const val NOVA_HALO_ICON_FRACTION = 0.38f

internal const val NOVA_HALO_RING_DOT_DP = 2.5f

private const val NOVA_HALO_DISABLE_WINDOW_BLURS = "disable_window_blurs"

private const val NOVA_HALO_HIGH_TEXT_CONTRAST = "high_text_contrast_enabled"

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
internal const val NOVA_HALO_BAR_LABEL_MIN_SP = 10f
internal const val NOVA_HALO_BAR_LABEL_STEP_SP = 0.5f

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

/** Glass-card row never goes under this. Hang-up stays in the row. */
internal const val NOVA_HALO_BUTTON_FLOOR_DP = NOVA_HALO_BUTTON_MIN_DP

internal const val NOVA_HALO_ROW_GUTTER_DP = 4f

/** Smallest gap between the wordmark block and the name block. */
internal const val NOVA_HALO_TITLE_BELOW_WORDMARK_DP = 8f

/** Narrowest gap once 48 dp circles no longer fit with a 4 dp gap. */
internal const val NOVA_HALO_ROW_GUTTER_FLOOR_DP = 1f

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

/** Glass-card content width for a window, after the 16 dp screen inset and the 16 dp card inset. */
internal fun novaHaloStageContentWidthDp(windowWidthDp: Float, wide: Boolean = false): Float {
    val column = (windowWidthDp - NOVA_HALO_BOTH_EDGES * NOVA_HALO_STAGE_HORIZONTAL_INSET_DP).coerceAtLeast(0f)
    return novaHaloCardInnerWidthDp(column, wide)
}

/** Inner width of the glass card. On a tablet the card stops at 560 dp, then the horizontal padding comes off. */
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
    val count = buttonCount.coerceAtLeast(0)
    val chrome = novaHaloButtonChrome(
        windowWidthDp = screenWidthDp,
        buttonCount = count,
        primaryCount = minOf(2, count),
        wide = wide,
    )
    val columnHeight = (screenHeightDp - NOVA_HALO_STAGE_BOTTOM_INSET_DP).coerceAtLeast(0f)
    return novaHaloResolveCard(
        controlsWidthDp = chrome.contentWidthDp,
        viewportHeightDp = novaHaloCardBudgetDp(columnHeight, fontScale, chrome.contentWidthDp),
        fontScale = fontScale,
        buttonCount = count,
        cardPadHDp = chrome.cardPadHDp,
        forceHideLabels = chrome.fit.hideLabels,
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
    val count = buttonCount.coerceAtLeast(0)
    val panel = minOf(screenWidthDp, NOVA_HALO_ONGOING_PANEL_MAX_DP)
    val chrome = novaHaloButtonChrome(
        windowWidthDp = panel,
        buttonCount = count,
        primaryCount = minOf(2, count),
        wide = wide,
    )
    return novaHaloResolveCard(
        controlsWidthDp = chrome.contentWidthDp,
        viewportHeightDp = novaHaloOngoingViewportDp(screenHeightDp, topBarDp, navigationBarDp, bannerDp),
        fontScale = fontScale,
        buttonCount = count,
        cardPadHDp = chrome.cardPadHDp,
        forceHideLabels = chrome.fit.hideLabels,
    ).fits
}

/** 58761 control row: 4 dp + 56 dp + 8 dp, one row, independent of font scale. */
fun novaHaloCompactBarHeightDp(availableWidthDp: Float, buttonCount: Int): Float =
    NOVA_HALO_VIDEO_PAD_TOP_DP + novaHaloCompactButtonDp(availableWidthDp, buttonCount) + NOVA_HALO_VIDEO_PAD_BOTTOM_DP

internal data class NovaHaloCompactRow(
    val buttonDp: Float,
    val gapDp: Float,
    val scrolls: Boolean,
)

/**
 * One video-bar row. The gap shrinks to 4 dp before the circles shrink, and nothing goes under 48 dp.
 * The row scrolls only when even that floor is wider than [availableWidthDp]. Hang-up is last,
 * so a row that does not scroll keeps it on screen.
 */
internal fun novaHaloCompactRow(availableWidthDp: Float, buttonCount: Int): NovaHaloCompactRow {
    if (buttonCount <= 0) return NovaHaloCompactRow(0f, 0f, scrolls = false)
    val gaps = buttonCount - 1
    if (gaps == 0) {
        val size = availableWidthDp.coerceAtMost(NOVA_HALO_VIDEO_BUTTON_DP).coerceAtLeast(NOVA_HALO_BUTTON_MIN_DP)
        return NovaHaloCompactRow(size, 0f, scrolls = availableWidthDp < NOVA_HALO_BUTTON_MIN_DP)
    }
    val designSum = NOVA_HALO_VIDEO_BUTTON_DP * buttonCount
    val gapAtDesign = (availableWidthDp - designSum) / gaps.toFloat()
    if (gapAtDesign >= NOVA_HALO_VIDEO_GAP_DP) {
        return NovaHaloCompactRow(NOVA_HALO_VIDEO_BUTTON_DP, NOVA_HALO_VIDEO_GAP_DP, scrolls = false)
    }
    val minGaps = NOVA_HALO_ROW_GUTTER_DP * gaps
    if (availableWidthDp >= designSum + minGaps) {
        val gap = (availableWidthDp - designSum) / gaps.toFloat()
        return NovaHaloCompactRow(NOVA_HALO_VIDEO_BUTTON_DP, gap, scrolls = false)
    }
    val minSum = NOVA_HALO_BUTTON_MIN_DP * buttonCount + minGaps
    if (availableWidthDp >= minSum && availableWidthDp > 0f) {
        val size = (availableWidthDp - minGaps) / buttonCount.toFloat()
        return NovaHaloCompactRow(size, NOVA_HALO_ROW_GUTTER_DP, scrolls = false)
    }
    return NovaHaloCompactRow(NOVA_HALO_BUTTON_MIN_DP, NOVA_HALO_ROW_GUTTER_DP, scrolls = true)
}

internal data class NovaHaloFixedRowFit(
    val buttonDp: Float,
    /** Space between two neighbouring circles: slot minus circle. */
    val gapDp: Float,
    /** True when the circles stay at 56 dp. */
    val even: Boolean,
)

/**
 * Video and group row. Every button has an equal slot (row / count) with its circle centred,
 * so two neighbouring circles are one slot minus one circle apart.
 * The circle is slot − 4 dp, at most 56 dp: the gap first shrinks to 4 dp, then the circles shrink
 * continuously from 56 to 48 dp. Below that the circles stay at 48 dp and the gap goes down to 1 dp;
 * narrower still, every circle shrinks the same way with 1 dp between them.
 * Nothing is hidden and the row does not scroll.
 */
internal fun novaHaloFixedRow(availableWidthDp: Float, buttonCount: Int): NovaHaloFixedRowFit {
    val count = buttonCount.coerceAtLeast(0)
    if (count == 0) return NovaHaloFixedRowFit(0f, 0f, even = true)
    val slot = availableWidthDp.coerceAtLeast(0f) / count
    val circle = novaHaloSlotCircle(
        slot = slot,
        max = NOVA_HALO_VIDEO_BUTTON_DP,
        floor = NOVA_HALO_BUTTON_FLOOR_DP,
        gap = NOVA_HALO_ROW_GUTTER_DP,
        gapFloor = NOVA_HALO_ROW_GUTTER_FLOOR_DP,
    )
    return NovaHaloFixedRowFit(circle, slot - circle, even = circle + 0.05f >= NOVA_HALO_VIDEO_BUTTON_DP)
}

/**
 * Splits [contentPx] into [count] whole-pixel slots that add up exactly to [contentPx].
 * The leftover pixels go one each to the middle slots, so the row stays symmetric where it can.
 */
internal fun novaHaloSlotWidthsPx(contentPx: Int, count: Int): List<Int> {
    if (count <= 0) return emptyList()
    val content = contentPx.coerceAtLeast(0)
    val base = content / count
    val extra = content % count
    val first = (count - extra) / 2
    return List(count) { index -> if (index >= first && index < first + extra) base + 1 else base }
}

/**
 * Circle diameter in pixels for the narrowest slot of the video/group row, same rule as [novaHaloFixedRow]:
 * min(56 dp, slot − 4 dp), never under 48 dp; below that 48 dp with at least 1 dp gap, then smaller.
 * The gaps are rounded up to whole pixels, so a circle never touches or overlaps its neighbour.
 */
internal fun novaHaloSlotCirclePx(slotPx: Int, density: Float): Int {
    val d = density.coerceAtLeast(MIN_DENSITY)
    return novaHaloSlotCircle(
        slot = slotPx.coerceAtLeast(0).toFloat(),
        max = (NOVA_HALO_VIDEO_BUTTON_DP * d).roundToInt().toFloat(),
        floor = (NOVA_HALO_BUTTON_FLOOR_DP * d).roundToInt().toFloat(),
        gap = ceil(NOVA_HALO_ROW_GUTTER_DP * d - PX_EPSILON),
        gapFloor = ceil(NOVA_HALO_ROW_GUTTER_FLOOR_DP * d - PX_EPSILON),
    ).toInt()
}

private fun novaHaloSlotCircle(slot: Float, max: Float, floor: Float, gap: Float, gapFloor: Float): Float {
    val comfortable = slot - gap
    if (comfortable + PX_EPSILON >= floor) return minOf(max, comfortable)
    val narrow = slot - gapFloor
    if (narrow + PX_EPSILON >= floor) return floor
    return narrow.coerceAtLeast(0f)
}

private const val MIN_DENSITY = 0.1f
private const val PX_EPSILON = 0.001f

/** True when [buttonCount] circles of 48 dp with at least 1 dp between them fit into [availableWidthDp]. */
internal fun novaHaloFixedRowFits(availableWidthDp: Float, buttonCount: Int): Boolean {
    if (buttonCount <= 0) return true
    val needed = NOVA_HALO_BUTTON_FLOOR_DP * buttonCount + NOVA_HALO_ROW_GUTTER_FLOOR_DP * (buttonCount - 1)
    return availableWidthDp + 0.05f >= needed
}

/** Hang-up is the last button. It stays on screen when the row does not have to scroll. */
internal fun novaHaloCompactHangUpVisible(availableWidthDp: Float, buttonCount: Int): Boolean =
    !novaHaloCompactRow(availableWidthDp, buttonCount).scrolls

fun novaHaloCompactButtonDp(availableWidthDp: Float, buttonCount: Int): Float =
    novaHaloCompactRow(availableWidthDp, buttonCount).buttonDp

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
    val primarySizeDp: Float = buttonSizeDp,
    val scrolls: Boolean = false,
    val gapDp: Float = NOVA_HALO_ROW_GUTTER_DP,
    val cardPadHDp: Float = NOVA_HALO_CARD_PAD_H_DP,
)

internal fun novaHaloPrimaryCount(buttons: List<NovaHaloButton>): Int =
    buttons.count { button ->
        button.style == NovaHaloButtonStyle.Accept || button.style == NovaHaloButtonStyle.Danger
    }

@Suppress("LongParameterList")
internal fun novaHaloResolveCard(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    requireEncryption: Boolean = false,
    primaryCount: Int = minOf(2, buttonCount.coerceAtLeast(0)),
    cardPadHDp: Float = NOVA_HALO_CARD_PAD_H_DP,
    forceHideLabels: Boolean = false,
): NovaHaloCardPlan {
    val primaries = primaryCount.coerceIn(0, buttonCount.coerceAtLeast(0))
    return when {
        buttonCount <= 0 -> novaHaloEmptyCardPlan(fits = true)
        viewportHeightDp <= 0f -> novaHaloIconCardPlan(
            controlsWidthDp,
            viewportHeightDp,
            buttonCount,
            fontScale,
            showEncryption = requireEncryption,
            primaryCount = primaries,
            cardPadHDp = cardPadHDp,
        )
        else -> novaHaloFittingCard(
            controlsWidthDp,
            viewportHeightDp,
            fontScale,
            buttonCount,
            requireEncryption,
            primaries,
            cardPadHDp,
            forceHideLabels,
        )
    }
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

@Suppress("LongParameterList")
private fun novaHaloFittingCard(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
    buttonCount: Int,
    requireEncryption: Boolean,
    primaryCount: Int,
    cardPadHDp: Float,
    forceHideLabels: Boolean,
): NovaHaloCardPlan {
    val design = novaHaloDesignCardPlan(
        controlsWidthDp,
        fontScale,
        buttonCount,
        showEncryption = true,
        primaryCount = primaryCount,
        cardPadHDp = cardPadHDp,
        forceHideLabels = forceHideLabels,
    )
    val plain = if (requireEncryption) {
        null
    } else {
        novaHaloDesignCardPlan(
            controlsWidthDp,
            fontScale,
            buttonCount,
            showEncryption = false,
            primaryCount = primaryCount,
            cardPadHDp = cardPadHDp,
            forceHideLabels = forceHideLabels,
        )
    }
    val chosen = when {
        design.heightDp <= viewportHeightDp -> design
        plain != null && plain.heightDp <= viewportHeightDp -> plain
        else -> novaHaloIconCardPlan(
            controlsWidthDp,
            viewportHeightDp,
            buttonCount,
            fontScale,
            showEncryption = requireEncryption,
            primaryCount = primaryCount,
            cardPadHDp = cardPadHDp,
        )
    }
    return chosen.copy(fits = chosen.heightDp <= viewportHeightDp && !chosen.scrolls)
}

@Suppress("LongParameterList")
private fun novaHaloDesignCardPlan(
    controlsWidthDp: Float,
    fontScale: Float,
    buttonCount: Int,
    showEncryption: Boolean,
    primaryCount: Int,
    cardPadHDp: Float,
    forceHideLabels: Boolean,
): NovaHaloCardPlan {
    // One line. Five buttons use 64/76, then the gap shrinks to 4 dp, then the width down to 48 dp.
    val perRow = buttonCount.coerceAtLeast(1)
    val fit = novaHaloFitButtons(
        contentWidthDp = controlsWidthDp,
        buttonCount = buttonCount,
        primaryCount = primaryCount.coerceIn(0, buttonCount),
    )
    val showLabels = !fit.hideLabels && !forceHideLabels
    val cell = controlsWidthDp / perRow.toFloat()
    val labelWidth = minOf(novaHaloButtonSlotDp(fontScale), cell)
    val lines = if (showLabels) novaHaloLabelLines(labelWidth, fontScale) else 0
    val height = novaHaloMeasuredCardHeight(
        NovaHaloCardMetrics(
            buttonSizeDp = maxOf(fit.regularDp, fit.primaryDp),
            rows = 1,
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
        buttonSizeDp = fit.regularDp,
        perRow = perRow,
        showLabels = showLabels,
        showEncryption = showEncryption,
        padTopDp = NOVA_HALO_CARD_PAD_TOP_DP,
        padBottomDp = NOVA_HALO_CARD_PAD_BOTTOM_DP,
        rowGapDp = NOVA_HALO_ROW_GAP_DP,
        labelLines = lines,
        labelWidthDp = labelWidth,
        fits = !fit.scrolls,
        primarySizeDp = fit.primaryDp,
        scrolls = fit.scrolls,
        gapDp = fit.gapDp,
        cardPadHDp = cardPadHDp,
    )
}

@Suppress("LongParameterList")
private fun novaHaloIconCardPlan(
    controlsWidthDp: Float,
    viewportHeightDp: Float,
    buttonCount: Int,
    fontScale: Float,
    showEncryption: Boolean,
    primaryCount: Int,
    cardPadHDp: Float,
): NovaHaloCardPlan {
    val count = buttonCount.coerceAtLeast(1)
    val fit = novaHaloFitButtons(
        contentWidthDp = controlsWidthDp,
        buttonCount = count,
        primaryCount = primaryCount.coerceIn(0, count),
    )
    // Labels are already off. Keep the short 48 dp target when the width allows it.
    val regular = minOf(NOVA_HALO_COMPACT_BUTTON_DP, fit.regularDp)
    val primary = minOf(NOVA_HALO_COMPACT_BUTTON_DP, fit.primaryDp)
    val size = maxOf(regular, primary)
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
        buttonSizeDp = regular,
        perRow = count,
        showLabels = false,
        showEncryption = showEncryption,
        padTopDp = NOVA_HALO_COMPACT_PAD_V_DP,
        padBottomDp = NOVA_HALO_COMPACT_PAD_V_DP,
        rowGapDp = 0f,
        labelLines = 0,
        labelWidthDp = size,
        fits = !fit.scrolls && height <= viewportHeightDp,
        primarySizeDp = primary,
        scrolls = fit.scrolls,
        gapDp = fit.gapDp,
        cardPadHDp = cardPadHDp,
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

private fun novaHaloLabelLines(columnWidthDp: Float, fontScale: Float): Int {
    val scale = novaHaloSaneFontScale(fontScale)
    val width = columnWidthDp.coerceAtLeast(1f)
    val charWidth = NOVA_HALO_LABEL_CHAR_EM * NOVA_HALO_LABEL_SP * scale
    val raw = ceil(NOVA_HALO_LONGEST_LABEL_CHARS.toFloat() * charWidth / width).toInt()
    return raw.coerceIn(1, NOVA_HALO_MAX_LABEL_LINES)
}
