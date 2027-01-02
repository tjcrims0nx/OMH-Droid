package com.openmind.harness

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.animation.PathInterpolator
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Shared native rendering of live Render .public-preview .stage, source
 * openmind-harness@75290943b88ceb2d98f206130ffcdc93084472b2 styles.css lines 276–337.
 * There is no raster asset, random effect or remotely loaded texture. CSS
 * percentages resolve in each pseudo element's 124%-sized box; each box's
 * transform origin is its center and the actual workspace is clipped.
 */
internal class PurpleStage(private val onScaleSuppressed: () -> Unit = {}) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ease = PathInterpolator(.42f, 0f, .58f, 1f)
    private var stageAlpha = 255
    // CSS gradients interpolate transparency at a fixed RGB, in premultiplied
    // alpha. Transparent stops use that same RGB to avoid a black fringe.
    private fun radial(rgb: Int, peakAlpha: Int, stops: FloatArray, alphas: IntArray): RadialGradient {
        require(stops.size == alphas.size && alphas.all { it in 0..peakAlpha })
        return RadialGradient(0f, 0f, 1f,
            IntArray(alphas.size) { (alphas[it] shl 24) or rgb }, stops, Shader.TileMode.CLAMP)
    }
    private val beforeFill = radial(0x302047, 0x99, floatArrayOf(0f,.58f,1f), intArrayOf(0x99,0,0))
    private val beforeRing = radial(0x7e42c4, 0x29,
        floatArrayOf(0f,.78f,.79f,.86f,1f), intArrayOf(0,0,0x29,0,0))
    private val afterFill = radial(0x44245b, 0x99, floatArrayOf(0f,.54f,1f), intArrayOf(0x99,0,0))
    private val afterRing = radial(0xaa61df, 0x35,
        floatArrayOf(0f,.76f,.77f,.88f,1f), intArrayOf(0,0,0x35,0,0))
    private val trailingPull = LightPull()
    private val leadingPull = LightPull()
    // Retain independent ambient clocks and touch state for the installed
    // same-phase instrumentation control, and static identity for Reduce Motion.
    private var start = -1L
    private var elapsed = 0L
    private var stageInset = 0
    private val frame = Runnable {
        if (ValueAnimator.areAnimatorsEnabled()) invalidateSelf() else onScaleSuppressed()
    }

    fun viewportLeft(pixels: Int) {
        val next = pixels.coerceAtLeast(0)
        if (stageInset != next) {
            stageInset = next
            leadingPull.clear(); trailingPull.clear()
            invalidateSelf()
        }
    }

    val acceptsPull: Boolean get() = start >= 0L

    fun pullToward(x: Float, y: Float, tracking: Boolean = false) {
        if (!acceptsPull || bounds.width() <= stageInset) return
        val localX = ((x * bounds.width() - stageInset) / (bounds.width() - stageInset)).coerceIn(0f,1f)
        val now = SystemClock.uptimeMillis()
        // Diffuse centers in stage (not inflated pseudo-box) coordinates.
        val ax = localX - 1.0208f
        val ay = y - .2024f
        val bx = localX - .066f
        val by = y - .81f
        val trailingWeight = (.5f + .62f * (bx * bx + by * by - ax * ax - ay * ay)).coerceIn(0f,1f)
        trailingPull.toward(ax, ay, localX, y, trailingWeight, tracking, now)
        leadingPull.toward(bx, by, localX, y, 1f - trailingWeight, tracking, now)
        invalidateSelf()
    }

    fun releasePull() {
        if (!acceptsPull) return
        val now = SystemClock.uptimeMillis()
        trailingPull.release(now); leadingPull.release(now)
        invalidateSelf()
    }

    // Reuse the existing two lights. Nearer light responds more; no flash, tint or layer.
    private class LightPull {
        private var since = -1L
        private var cancelling = false
        private var tracking = false
        private var fromX = 0f
        private var fromY = 0f
        private var targetX = 0f
        private var targetY = 0f
        var contactX = 0f
            private set
        var contactY = 0f
            private set
        var bendWeight = 0f
            private set
        var x = 0f
            private set
        var y = 0f
            private set

        fun toward(dx: Float, dy: Float, atX: Float, atY: Float, bend: Float, follow: Boolean, now: Long) {
            sample(now)
            contactX = atX
            contactY = atY
            bendWeight = bend
            since = now
            cancelling = false
            tracking = follow
            fromX = x
            fromY = y
            val reach = .12f * (1f - (dx * dx + dy * dy) * .8f).coerceIn(0f, 1f)
            targetX = (dx * reach).coerceIn(-.038f, .038f)
            targetY = (dy * reach).coerceIn(-.038f, .038f)
        }

        fun release(now: Long) {
            sample(now)
            if (since < 0L) return
            since = now
            cancelling = true
            fromX = x
            fromY = y
        }

        fun sample(now: Long) {
            if (since < 0L) return
            val age = now - since
            if (cancelling) {
                if (age >= 200L) clear() else {
                    val rest = 1f - smooth(age / 200f)
                    x = fromX * rest
                    y = fromY * rest
                }
            } else if (tracking || age < 180L) {
                // A faster ease for successive samples keeps the bend under a moving finger.
                val phase = smooth(if (tracking) (age / 80f).coerceAtMost(1f) else age / 180f)
                x = fromX + (targetX - fromX) * phase
                y = fromY + (targetY - fromY) * phase
            } else if (age < 1160L) {
                val release = 1f - smooth((age - 180L) / 980f)
                x = targetX * release
                y = targetY * release
            } else clear()
        }

        private fun smooth(t: Float) = t * t * (3f - 2f * t)

        fun clear() {
            since = -1L
            x = 0f
            y = 0f
        }
    }


    fun motion(enabled: Boolean) {
        if (enabled == acceptsPull) return
        val now = SystemClock.uptimeMillis()
        if (enabled) start = now else {
            elapsed += now - start
            start = -1L
            trailingPull.clear(); leadingPull.clear()
            unscheduleSelf(frame)
        }
        invalidateSelf()
    }

    private fun progress(time: Long, leg: Long, lead: Long): Float {
        val cycle = (time + lead) % (2 * leg)
        val linear = if (cycle <= leg) cycle else 2 * leg - cycle
        return ease.getInterpolation(linear.toFloat() / leg)
    }

    private fun ellipse(canvas: Canvas, shader: Shader, cx: Float, cy: Float, rx: Float, ry: Float) {
        val save = canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(rx, ry)
        paint.shader = shader
        paint.alpha = stageAlpha
        canvas.drawPaint(paint)
        canvas.restoreToCount(save)
    }

    private fun farthestCorner(canvas: Canvas, shader: Shader, cx: Float, cy: Float) {
        // CSS default ellipse farthest-corner retains the farthest-side
        // radii ratio, then scales until the farthest corner lies on it.
        val diagonal = sqrt(2f)
        ellipse(canvas, shader, cx, cy, max(cx, 1f-cx)*diagonal, max(cy, 1f-cy)*diagonal)
    }

    private fun layer(canvas: Canvas, w: Float, h: Float, before: Boolean,
                      tx: Float, ty: Float, angle: Float, pull: LightPull?) {
        val saved = canvas.save()
        val pw = w*1.24f
        val ph = h*1.24f
        canvas.translate(-.12f*w + tx*pw + (pull?.x ?: 0f)*w,
            -.12f*h + ty*ph + (pull?.y ?: 0f)*h)
        canvas.rotate(angle, pw*.5f, ph*.5f)
        canvas.scale(pw,ph)
        // Native-only, bounded gesture deformation of the same existing two
        // layers. At idle, or Reduce Motion, no effect modifies the CSS art.
        if (pull != null && pull.bendWeight > 0f) {
            val stretch = minOf(.055f,(kotlin.math.abs(pull.x)+kotlin.math.abs(pull.y))*.82f)*pull.bendWeight
            if (stretch > 0f) {
                val cx = (pull.contactX+.12f)/1.24f
                val cy = (pull.contactY+.12f)/1.24f
                canvas.translate(cx,cy)
                canvas.skew(.60f*pull.y*pull.bendWeight, -.60f*pull.x*pull.bendWeight)
                canvas.scale(1f+stretch,1f-.55f*stretch)
                canvas.translate(-cx,-cy)
            }
        }
        canvas.clipRect(0f,0f,1f,1f)
        // CSS lists topmost background first, so paint the diffuse layer
        // first, then its ring. ::after overlays ::before.
        if (before) {
            farthestCorner(canvas,beforeFill,.15f,.75f)
            ellipse(canvas,beforeRing,.13f,.66f,.89f,.32f)
        } else {
            farthestCorner(canvas,afterFill,.92f,.26f)
            ellipse(canvas,afterRing,.93f,.25f,.83f,.36f)
        }
        canvas.restoreToCount(saved)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        paint.shader = null
        paint.color = 0xff100d17.toInt()
        paint.alpha = stageAlpha
        canvas.drawRect(bounds,paint)
        val inset = stageInset.coerceAtMost(bounds.width())
        val w = (bounds.width()-inset).toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val saved = canvas.save()
        canvas.clipRect(bounds.left+inset,bounds.top,bounds.right,bounds.bottom)
        canvas.translate((bounds.left+inset).toFloat(),bounds.top.toFloat())
        val now = SystemClock.uptimeMillis()
        if (start >= 0L) {
            val time = elapsed + now - start
            val before = progress(time,11000L,4000L)
            val after = progress(time,15000L,9000L)
            leadingPull.sample(now); trailingPull.sample(now)
            layer(canvas,w,h,true,-.04f+.09f*before,-.04f+.08f*before,-4f+7f*before,leadingPull)
            layer(canvas,w,h,false,.04f-.08f*after,.03f-.07f*after,2f-6f*after,trailingPull)
            unscheduleSelf(frame); scheduleSelf(frame,now+50L)
        } else {
            layer(canvas,w,h,true,0f,0f,0f,null)
            layer(canvas,w,h,false,0f,0f,0f,null)
        }
        canvas.restoreToCount(saved)
        paint.shader = null
    }

    override fun setAlpha(value: Int) { stageAlpha = value.coerceIn(0,255); invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    override fun getAlpha() = stageAlpha
    @Deprecated("Legacy Drawable format API") override fun getOpacity() =
        if (stageAlpha == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT
}
