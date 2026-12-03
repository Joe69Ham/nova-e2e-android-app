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
package com.wire.android.ui.calling.common

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wire.android.R
import com.wire.android.model.ImageAsset
import com.wire.android.model.NameBasedAvatar
import com.wire.android.model.UserAvatarData
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.common.avatar.UserProfileAvatar
import com.wire.android.ui.common.avatar.UserProfileAvatarType
import com.wire.android.ui.common.colorsScheme
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.nova.NovaJelliesMode
import com.wire.android.ui.nova.NovaWebJellies
import com.wire.android.ui.theme.wireTypography
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import androidx.compose.ui.platform.LocalLocale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/** Phones stay compact. Tablets and unfolded foldables (width at least 600 dp) use the large stage. */
const val CALL_WIDE_LAYOUT_MIN_WIDTH_DP = 600

private const val BACKDROP_BLUR_RADIUS_DP = 56
private const val PULSE_DURATION_MILLIS = 1800
private const val PORTRAIT_PHONE_DP = 176
private const val PORTRAIT_WIDE_DP = 248
private const val NAME_PHONE_SP = 28
private const val NAME_WIDE_SP = 40
private const val NAME_LINE_PHONE_SP = 34
private const val NAME_LINE_WIDE_SP = 48

private val CallBackdropTop = Color(0xFF05070A)
private val CallBackdropMid = Color(0xFF1A1D22)
private val CallScrim = Color(0x9905070A)
private val CallPortraitRim = Color(0xCCF2F4F6)

/**
 * ASCII jellyfish from the web app, drawn behind the portrait.
 * Off unless this is set: a WebView over a live call was not checked for dropped frames.
 */
object CallScreenStyle {
    var showBackgroundJellies: Boolean = false
}

@Composable
fun isCallWideLayout(): Boolean =
    // Nova E2E: nur echte Tablets (kürzeste Seite), nicht Telefone im Querformat (Grok 01.12.)
    LocalConfiguration.current.smallestScreenWidthDp >= CALL_WIDE_LAYOUT_MIN_WIDTH_DP

@Composable
fun callDisplayName(conversationName: ConversationName?): String = when (conversationName) {
    is ConversationName.Known -> conversationName.name
    is ConversationName.Unknown -> stringResource(id = conversationName.resourceId)
    else -> ""
}

@Composable
fun ringingSubtitle(
    groupCallerName: String?,
    conversationTypeForCall: ConversationTypeForCall,
): String {
    val label = if (groupCallerName != null) {
        if (conversationTypeForCall == ConversationTypeForCall.Conference) {
            stringResource(R.string.calling_label_incoming_call_someone_calling)
        } else {
            stringResource(R.string.calling_label_incoming_call)
        }
    } else {
        stringResource(R.string.calling_label_ringing_call)
    }
    return if (groupCallerName.isNullOrBlank()) label else "$groupCallerName $label"
}

/**
 * Full-screen backdrop. Android 12 and newer blur the profile photo.
 * Older versions, and calls without a photo, use a darkened Nova gradient.
 */
@Composable
fun CallAudioBackdrop(
    avatarAsset: ImageAsset.UserAvatarAsset?,
    modifier: Modifier = Modifier,
    showPictureInPreview: Boolean = false,
) {
    val painter = rememberCallAvatarPainter(avatarAsset, showPictureInPreview)
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && painter != null
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(CallBackdropTop, CallBackdropMid, CallBackdropTop)
                )
            )
    ) {
        if (canBlur && painter != null) {
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(BACKDROP_BLUR_RADIUS_DP.dp)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CallScrim)
            )
        }
        if (CallScreenStyle.showBackgroundJellies) {
            NovaWebJellies(
                mode = NovaJelliesMode.CHAT,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun CallAudioIdentity(
    name: String,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    pulsing: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    isCbrEnabled: Boolean = false,
    showPictureInPreview: Boolean = false,
    onMinimise: (() -> Unit)? = null,
    nameTrailing: @Composable RowScope.() -> Unit = {},
    belowName: @Composable () -> Unit = {},
) {
    val wide = isCallWideLayout()
    val portraitSize = if (wide) PORTRAIT_WIDE_DP.dp else PORTRAIT_PHONE_DP.dp
    val nameStyle = MaterialTheme.wireTypography.title01.copy(
        fontSize = if (wide) NAME_WIDE_SP.sp else NAME_PHONE_SP.sp,
        lineHeight = if (wide) NAME_LINE_WIDE_SP.sp else NAME_LINE_PHONE_SP.sp,
        fontWeight = FontWeight.Medium,
    )
    Box(modifier = modifier.fillMaxSize()) {
        if (onMinimise != null) {
            IconButton(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = dimensions().spacing16x, start = dimensions().spacing6x)
                    .rotate(180f),
                onClick = onMinimise
            ) {
                Image(
                    painter = painterResource(id = com.wire.android.ui.common.R.drawable.ic_collapse),
                    contentDescription = stringResource(id = R.string.calling_minimize_view),
                )
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = dimensions().spacing24x),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (isCbrEnabled) {
                Text(
                    text = stringResource(id = R.string.calling_constant_bit_rate_indication).uppercase(
                        LocalLocale.current.platformLocale
                    ),
                    color = colorsScheme().secondaryText,
                    style = MaterialTheme.wireTypography.title03,
                )
            }
            PulsingPortrait(
                name = name,
                avatarAsset = avatarAsset,
                accentId = accentId,
                size = portraitSize,
                pulsing = pulsing,
                showPictureInPreview = showPictureInPreview,
            )
            Row(
                modifier = Modifier.padding(top = dimensions().spacing16x),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = name,
                    color = colorsScheme().onBackground,
                    style = nameStyle,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
                nameTrailing()
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = colorsScheme().onBackground,
                    style = MaterialTheme.wireTypography.body01,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = dimensions().spacing8x)
                )
            }
            EndToEndEncryptedLine(
                modifier = Modifier.padding(top = dimensions().spacing8x)
            )
            belowName()
        }
    }
}

@Composable
private fun EndToEndEncryptedLine(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.calling_end_to_end_encrypted)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(id = com.wire.android.ui.common.R.drawable.ic_lock),
            contentDescription = label,
            tint = colorsScheme().secondaryText,
            modifier = Modifier.size(dimensions().spacing14x)
        )
        Text(
            text = label,
            color = colorsScheme().secondaryText,
            style = MaterialTheme.wireTypography.body03,
            modifier = Modifier.padding(start = dimensions().spacing4x)
        )
    }
}

@Composable
private fun PulsingPortrait(
    name: String,
    avatarAsset: ImageAsset.UserAvatarAsset?,
    accentId: Int,
    size: androidx.compose.ui.unit.Dp,
    pulsing: Boolean,
    showPictureInPreview: Boolean,
) {
    val animationsEnabled = rememberSystemAnimationsEnabled()
    val ringSpace = if (widePortraitRings(pulsing, animationsEnabled)) size * 1.35f else size
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(ringSpace)) {
        if (pulsing && animationsEnabled) {
            PulseRings(modifier = Modifier.fillMaxSize())
        }
        val painter = rememberCallAvatarPainter(avatarAsset, showPictureInPreview)
        if (painter != null) {
            Image(
                painter = painter,
                contentDescription = stringResource(
                    com.wire.android.ui.common.R.string.content_description_user_avatar
                ),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
                    .border(width = 1.5.dp, color = CallPortraitRim, shape = CircleShape)
            )
        } else {
            UserProfileAvatar(
                avatarData = UserAvatarData(
                    asset = null,
                    nameBasedAvatar = NameBasedAvatar(name, accentId)
                ),
                size = size,
                padding = 0.dp,
                avatarBorderWidth = 1.5.dp,
                avatarBorderColor = CallPortraitRim,
                type = UserProfileAvatarType.WithoutIndicators,
            )
        }
    }
}

private fun widePortraitRings(pulsing: Boolean, animationsEnabled: Boolean): Boolean =
    pulsing && animationsEnabled

@Composable
private fun PulseRings(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "call-pulse")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = PULSE_DURATION_MILLIS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "call-pulse-progress",
    )
    val ringColor = colorsScheme().primary
    Canvas(modifier = modifier) {
        val minSide = size.minDimension
        repeat(2) { index ->
            val phase = (progress + index * 0.5f) % 1f
            val radius = minSide * (0.38f + phase * 0.14f)
            drawCircle(
                color = ringColor.copy(alpha = (1f - phase) * 0.55f),
                radius = radius,
                center = Offset(size.width / 2f, size.height / 2f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
internal fun rememberSystemAnimationsEnabled(): Boolean {
    if (LocalInspectionMode.current) return true
    return rememberSystemAnimationsEnabledFromSettings()
}

@Composable
private fun rememberSystemAnimationsEnabledFromSettings(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var enabled by remember { mutableStateOf(areSystemAnimationsEnabled(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = areSystemAnimationsEnabled(resolver)
            }
        }
        animationScaleUris().forEach { uri ->
            resolver.registerContentObserver(uri, false, observer)
        }
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

private fun areSystemAnimationsEnabled(resolver: ContentResolver): Boolean =
    animationScaleNames.all { name -> Settings.Global.getFloat(resolver, name, 1f) > 0f }

/** Gleiche Schalter-Entscheidung für Halo, Übergänge, Sheets und den Verbindungs-Kreisel. */
enum class CallMotion { Animated, Still }

fun callMotion(animationsEnabled: Boolean): CallMotion =
    if (animationsEnabled) CallMotion.Animated else CallMotion.Still

/**
 * Sheet-Wechsel (Ausklappen, Einklappen, Scrim) laufen über denselben Schalter wie der Rest des Anrufs.
 * Aus: die Animation läuft mit Skala 0 und springt auf den Zielzustand.
 */
suspend fun runCallSheetChange(animationsEnabled: Boolean, change: suspend () -> Unit) {
    if (callMotion(animationsEnabled) == CallMotion.Still) {
        withContext(StillCallMotion) { change() }
    } else {
        change()
    }
}

private object StillCallMotion : MotionDurationScale {
    override val scaleFactor: Float = 0f
    override val key: CoroutineContext.Key<*> = MotionDurationScale
}

fun callContentTransform(animationsEnabled: Boolean, animated: ContentTransform): ContentTransform =
    if (callMotion(animationsEnabled) == CallMotion.Animated) {
        animated
    } else {
        EnterTransition.None togetherWith ExitTransition.None
    }

fun showConnectingSpinner(animationsEnabled: Boolean): Boolean =
    callMotion(animationsEnabled) == CallMotion.Animated

private fun animationScaleUris(): List<Uri> = animationScaleNames.map { Settings.Global.getUriFor(it) }

private val animationScaleNames = listOf(
    Settings.Global.ANIMATOR_DURATION_SCALE,
    Settings.Global.TRANSITION_ANIMATION_SCALE,
    Settings.Global.WINDOW_ANIMATION_SCALE,
)

@Composable
internal fun rememberCallAvatarPainter(
    avatarAsset: ImageAsset.UserAvatarAsset?,
    showPictureInPreview: Boolean,
): Painter? {
    val inspection = LocalInspectionMode.current
    return when {
        inspection && showPictureInPreview ->
            painterResource(com.wire.android.ui.common.R.drawable.mock_image)

        inspection || avatarAsset == null -> null
        else -> avatarAsset.paint()
    }
}
