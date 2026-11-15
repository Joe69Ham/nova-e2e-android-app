/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.android.ui.authentication.login

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Background colour of the Nova sign-in screens. */
val NovaBackdropColor = Color(0xFF05070A)

/**
 * Sign-in backdrop: a few jellyfish at different depths, drawn as soft silver shapes.
 *
 * Swimming follows the Nova web app: the bell closes quickly and opens slowly, each closing pushes the jellyfish
 * forward along its heading, then it glides, loses speed and sinks a little. The tentacles follow later than the bell.
 * Front jellyfish are larger and brighter, the ones further back are smaller, dimmer and slower.
 *
 * Kept cheap on purpose: about 20 frames per second, only the draw phase is repeated, nothing is allocated while
 * drawing, the loop only runs while the screen is resumed, and with the system setting "remove animations"
 * (animator duration scale 0) the picture is static.
 */
@Composable
fun NovaJellyfishBackground(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val inspection = LocalInspectionMode.current
    val scene = remember { NovaJellyfishScene() }
    var frame by remember { mutableIntStateOf(0) }

    if (!inspection) {
        LaunchedEffect(lifecycleOwner, scene) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // read again on every resume, the user may have changed the setting in between
                val animatorScale = runCatching {
                    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                }.getOrDefault(1f)
                if (animatorScale == 0f) return@repeatOnLifecycle
                var last = 0L
                while (true) {
                    delay(FRAME_DELAY_MS)
                    val now = withFrameNanos { it }
                    val dt = if (last == 0L) 0f else min(MAX_STEP_SECONDS, (now - last) / NANOS_PER_SECOND)
                    last = now
                    scene.advance(dt)
                    frame++
                }
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        // the frame counter is read in the draw phase only: a new frame redraws, it does not recompose
        if (frame >= 0) scene.draw(this)
    }
}

private const val FRAME_DELAY_MS = 42L
private const val NANOS_PER_SECOND = 1_000_000_000f
private const val MAX_STEP_SECONDS = 0.1f

/** Share of a pulse used for closing the bell; the rest is opening and gliding. */
private const val STROKE = 0.26f

/** Push of one full closing (bell radii per second), loss of speed per second, slow sinking (bell radii per second). */
private const val PUSH = 1f
private const val DRAG = 1.2f
private const val SINK = 0.095f

/** Pulse cycles the closing needs to travel one bell radius down the tentacles. */
private const val WAVE_DELAY = 0.06f
private const val TENTACLE_SEGMENTS = 10
private const val ARMS = 3
private const val CIRCLE_K = 0.5523f
private const val SILVER = 0xFFDFE4E9

private fun clamp(v: Float, a: Float, b: Float): Float = if (v < a) a else if (v > b) b else v

/** How far the bell is closed (0 = open, 1 = closed) at a point of the pulse: quick closing, slower opening. */
private fun squeezeAt(cycle: Float): Float {
    val c = cycle - floor(cycle)
    if (c < STROKE) return 0.5f - 0.5f * cos(PI.toFloat() * c / STROKE)
    val open = min(1f, (c - STROKE) / 0.62f)
    return (1f - open).pow(3)
}

private class Jelly(
    val homeX: Float,
    val homeY: Float,
    /** Bell radius relative to the canvas height. */
    val size: Float,
    /** 1 = front, smaller = further back (smaller, dimmer, slower). */
    val depth: Float,
    val seed: Float,
    val strands: Int,
) {
    val period = 3.6f + (1f - depth) * 3.2f + ((seed * 0.37f) % 1f) * 0.5f
    var x = homeX
    var y = homeY
    var heading = 0.18f * sin(seed * 3.1f)
    var trail = heading
    var speed = 0f
    var cycle = (seed * 0.29f) % 1f
    var squeeze = squeezeAt(cycle)
    val alpha = 0.08f + 0.17f * depth

    // strokes depend on the bell radius only, so they are rebuilt on a size change and not per frame
    var rim = Stroke(1f)
    var strokeRadius = 0f
}

private class NovaJellyfishScene {
    private val jellies = arrayOf(
        Jelly(homeX = 0.80f, homeY = 0.14f, size = 0.040f, depth = 0.32f, seed = 5.2f, strands = 4),
        Jelly(homeX = 0.30f, homeY = 0.86f, size = 0.050f, depth = 0.42f, seed = 4.1f, strands = 4),
        Jelly(homeX = 0.20f, homeY = 0.26f, size = 0.058f, depth = 0.55f, seed = 2.2f, strands = 5),
        Jelly(homeX = 0.70f, homeY = 0.56f, size = 0.095f, depth = 1.00f, seed = 0.0f, strands = 7),
    )
    private val bell = Path()
    private val color = Color(SILVER)
    private var time = 0f
    private var width = 0f
    private var height = 0f
    private var warmedUp = false

    fun advance(dt: Float) {
        if (width < 1f || height < 1f || dt <= 0f) return
        time += dt
        for (jelly in jellies) swim(jelly, dt)
    }

    private fun swim(jelly: Jelly, dt: Float) {
        val radius = jelly.size * height
        jelly.cycle = (jelly.cycle + dt / jelly.period) % 1f
        val squeeze = squeezeAt(jelly.cycle)
        val closing = squeeze - jelly.squeeze
        jelly.squeeze = squeeze
        // the target wanders slowly around the home point (less for the ones further back)
        val reach = 0.5f + 0.5f * jelly.depth
        val targetX = jelly.homeX +
                (0.08f * sin(time * 0.09f + jelly.seed) + 0.03f * sin(time * 0.041f + jelly.seed * 2.3f)) * reach
        val targetY = jelly.homeY +
                (0.07f * sin(time * 0.067f + jelly.seed * 1.7f) + 0.03f * sin(time * 0.029f + jelly.seed)) * reach
        // below the target: stronger strokes; above it: weak strokes, so it sinks back
        val effort = clamp(0.5f + (jelly.y - targetY) * height / (radius * 2f), 0.15f, 1.5f)
        if (closing > 0f) jelly.speed += closing * PUSH * effort
        jelly.speed *= exp(-DRAG * dt)
        // lean towards the target, plus a slow wobble of its own
        val wanted = clamp((targetX - jelly.x) * width / (radius * 2.5f), -0.55f, 0.55f) +
                0.16f * sin(time * 0.21f + jelly.seed * 2.9f)
        jelly.heading += (wanted - jelly.heading) * (1f - exp(-dt / 2.6f))
        jelly.trail += (jelly.heading - jelly.trail) * (1f - exp(-dt / 1.8f))
        jelly.x += jelly.speed * radius * sin(jelly.heading) * dt / width
        jelly.y += (SINK - jelly.speed * cos(jelly.heading)) * radius * dt / height
        // safety net (for example after a rotation of the screen): back home
        if (abs(jelly.x - jelly.homeX) > 0.4f || abs(jelly.y - jelly.homeY) > 0.45f ||
            jelly.x.isNaN() || jelly.y.isNaN() || jelly.heading.isNaN()
        ) {
            jelly.x = jelly.homeX
            jelly.y = jelly.homeY
            jelly.heading = 0f
            jelly.trail = 0f
            jelly.speed = 0f
        }
    }

    fun draw(scope: DrawScope) {
        width = scope.size.width
        height = scope.size.height
        if (width < 40f || height < 40f) return
        if (!warmedUp) {
            // let the jellyfish swim for a few seconds first, so they do not all start from rest
            // (this is also the pose of the static picture)
            warmedUp = true
            repeat(60) { advance(MAX_STEP_SECONDS) }
        }
        for (jelly in jellies) scope.drawJelly(jelly)
    }

    private fun DrawScope.drawJelly(jelly: Jelly) {
        val radius = jelly.size * height
        if (jelly.strokeRadius != radius) {
            jelly.strokeRadius = radius
            jelly.rim = Stroke(width = (radius * 0.05f).coerceAtLeast(1f))
        }
        val squeeze = jelly.squeeze
        val rush = clamp(jelly.speed / 0.45f, 0f, 1.4f)
        val bend = jelly.heading - jelly.trail
        val alpha = jelly.alpha

        withTransform({
            translate(jelly.x * width, jelly.y * height)
            rotate(degrees = jelly.heading * DEGREES_PER_RADIAN, pivot = Offset.Zero)
        }) {
            // tentacles and arms first, the bell covers their roots
            val total = jelly.strands + ARMS
            for (i in 0 until total) {
                val arm = i >= jelly.strands
                val k = if (arm) i - jelly.strands else i
                val start: Float
                val length: Float
                val phase: Float
                val thickness: Float
                if (arm) {
                    // three wider, shorter arms in the middle
                    start = (k - 1) * 0.26f
                    length = 1.25f + k * 0.18f
                    phase = k * 2.1f + jelly.seed + 0.7f
                    thickness = 0.085f
                } else {
                    val spread = if (jelly.strands == 1) 0f else k / (jelly.strands - 1f) * 2f - 1f
                    start = spread * 0.82f
                    length = 2.3f + ((k * 7) % 5) * 0.32f
                    phase = k * 1.37f + jelly.seed
                    thickness = 0.035f + ((k * 3) % 4) * 0.006f
                }
                val reach = length * (1f + 0.08f * rush)
                val sway = 1f - 0.35f * min(1f, rush)
                var previousX = 0f
                var previousY = 0f
                for (s in 0..TENTACLE_SEGMENTS) {
                    val along = s / TENTACLE_SEGMENTS.toFloat()
                    val v = along * reach
                    // pulled together by the closing (later further down), streaming behind when fast,
                    // trailing after a turn
                    val pull = squeezeAt(jelly.cycle - v * WAVE_DELAY)
                    val wobble = (
                            sin(v * 2.1f - time * 0.75f + phase) * (0.04f + 0.11f * along) +
                                    sin(v * 0.9f + time * 0.4f + phase) * 0.05f * along
                            ) * sway
                    val u = start * (1f - 0.3f * along) * (1f - 0.22f * pull - 0.16f * rush * along) +
                            wobble + bend * v * along
                    val px = u * radius
                    val py = v * radius
                    if (s > 0) {
                        drawLine(
                            color = color,
                            start = Offset(previousX, previousY),
                            end = Offset(px, py),
                            strokeWidth = (thickness * (1f - 0.6f * along) * radius).coerceAtLeast(1f),
                            cap = StrokeCap.Round,
                            alpha = alpha * (if (arm) 0.55f else 0.8f) * (1f - 0.85f * along),
                        )
                    }
                    previousX = px
                    previousY = py
                }
            }

            // bell: a dome that becomes narrower and a little taller while it closes, the rim most
            val top = -0.92f * (1f + 0.08f * squeeze) * radius
            val wide = (1f - 0.10f * squeeze) * radius
            val rimHalf = (1f - 0.30f * squeeze) * radius * 0.96f
            val hem = (0.16f - 0.10f * squeeze) * radius
            bell.rewind()
            bell.moveTo(-rimHalf, 0f)
            bell.cubicTo(-wide * 1.06f, top * 0.42f, -wide * CIRCLE_K, top, 0f, top)
            bell.cubicTo(wide * CIRCLE_K, top, wide * 1.06f, top * 0.42f, rimHalf, 0f)
            bell.quadraticTo(0f, hem, -rimHalf, 0f)
            bell.close()
            drawPath(path = bell, color = color, alpha = alpha * 0.42f)
            drawPath(path = bell, color = color, alpha = alpha, style = jelly.rim)
            // glow inside the bell, a little brighter while it is closed
            val glowWidth = wide * 0.95f
            val glowHeight = -top * 0.5f
            drawOval(
                color = color,
                topLeft = Offset(-glowWidth / 2f, top * 0.62f),
                size = Size(glowWidth, glowHeight),
                alpha = alpha * (0.30f + 0.20f * squeeze),
            )
        }
    }

    private companion object {
        const val DEGREES_PER_RADIAN = 57.29578f
    }
}
