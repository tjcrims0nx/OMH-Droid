package com.openmind.harness

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Animated purple wave, matching the iOS interface: a glowing sine wave
 * with a 12-second seamless loop. The phase advances 0 -> 2*PI over 12s
 * with linear easing; every component is periodic in the phase, so the
 * loop restarts without a visible jump. Compose's infinite transition
 * drives it at the display refresh rate.
 *
 * [onPhase] reports the current phase (0..2*PI) after each frame, so
 * tests can verify the 12-second loop. Nothing in the UI reads it.
 *
 * Phase reporting uses LaunchedEffect(phase), not SideEffect: the phase
 * is only read inside the Canvas draw scope (which subscribes for
 * redraw, not recomposition), so a SideEffect never re-ran and the
 * reported phase stayed at its initial 0.0 even while the wave drew.
 * LaunchedEffect keyed on the phase re-runs on every phase change.
 * Draw cost is kept low for the TCG software emulator (48 steps, a
 * narrower glow) so the animation does not saturate the emulator CPU.
 */
@Composable
fun PurpleWave(modifier: Modifier = Modifier, onPhase: (Float) -> Unit = {}) {
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )
    LaunchedEffect(phase) { onPhase(phase) }
    Canvas(modifier = modifier.fillMaxWidth().height(110.dp)) {
        val w = size.width
        val h = size.height
        val midY = h * 0.55f
        val path = Path()
        val steps = 48
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = w * t
            // Two sine components, both periodic in phase so the 12s loop
            // is seamless: a slow swell and a faster ripple.
            val y = midY +
                sin(t * 2f * PI.toFloat() + phase) * h * 0.22f +
                sin(t * 4f * PI.toFloat() + phase * 0.5f) * h * 0.10f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        // Glow: wide, faint strokes under a bright core stroke.
        drawPath(
            path = path,
            color = OmhAccent.copy(alpha = 0.12f),
            style = Stroke(width = 18f, cap = StrokeCap.Round)
        )
        drawPath(
            path = path,
            color = OmhAccent.copy(alpha = 0.30f),
            style = Stroke(width = 8f, cap = StrokeCap.Round)
        )
        drawPath(
            path = path,
            color = OmhAccentLight.copy(alpha = 0.85f),
            style = Stroke(width = 3f, cap = StrokeCap.Round)
        )
    }
}
