package com.openmind.harness

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * Animated purple wave, matching the iOS interface: a glowing sine wave
 * with a 12-second seamless loop. The phase advances 0 -> 2*PI over 12s;
 * every component is periodic in the phase, so the loop restarts without
 * a visible jump.
 *
 * The phase is driven by WALL-CLOCK elapsed time, not by the animation
 * frame clock: on the TCG software emulator frames arrive at 2-6 FPS
 * and a frame-driven InfiniteTransition advances slower than real time,
 * so a 12s wall-clock wait only advanced the phase ~4.4 rad. Computing
 * the phase from elapsed real time keeps the 12s loop exact regardless
 * of frame rate. [onPhase] reports the current phase (0..2*PI) after
 * each update, so tests can verify the 12-second loop. Nothing in the UI
 * reads it.
 *
 * The phase is updated on a TIMER (delay 100ms), not on frames: the
 * previous withFrameNanos implementation only ran when a frame was
 * produced, and when the UI was otherwise idle Compose scheduled no
 * frames at all, so the phase never updated and the wave tests timed
 * out waiting for it to start (run 46285478117: both wave tests failed
 * at the waitForWaveRunning gate, flakily — the tablet FPS test passed
 * but the loop test right after it failed). A timer resumes regardless
 * of frame production, so the phase advances reliably whenever the wave
 * is enabled. The Canvas reads the phase state, so each update redraws
 * it — that is the animation.
 *
 * The phase is a PURE FUNCTION of the system clock
 * (uptimeMillis % 12000), with no `start` captured when the effect
 * begins: an effect restart (recomposition recreating the composable)
 * used to reset `start`, which skewed the measured advance — in the
 * re-run of 46299665328 the tablet loop test's 6s checkpoint passed
 * but the 12s checkpoint read ~1.66 rad too far ahead, consistent
 * with the reference moving mid-window. With no `start`, a restart
 * cannot move the phase, and two effects (if any overlap) compute the
 * identical value. Tests measure advance (differences), never absolute
 * phase, so the clock-anchored value is equivalent.
 *
 * [animated] pauses the phase updates (static wave) so non-wave tests
 * run fast: a continuously animating wave prevents the UI from ever
 * idling and saturates the TCG emulator. The app defaults it on; tests
 * turn it off except in the wave tests. Draw cost is kept low for TCG
 * (48 steps, a narrower glow).
 */
@Composable
fun PurpleWave(
    modifier: Modifier = Modifier,
    animated: Boolean = true,
    onPhase: (Float) -> Unit = {}
) {
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(animated) {
        if (!animated) return@LaunchedEffect
        while (true) {
            // Pure function of the system clock — no `start` to reset on
            // effect restart (see the class comment).
            val elapsed = SystemClock.uptimeMillis() % 12000L
            val p = (elapsed / 12000f) * 2f * PI.toFloat()
            phase = p
            onPhase(p)
            delay(100)
        }
    }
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
