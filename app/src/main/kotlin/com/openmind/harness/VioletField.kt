package com.openmind.harness

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * First-party native empty-state backdrop. The two pools of light and the fine dot sheet
 * are decorative pixels, not child Views: they never take focus, accept input or speak.
 * A single four-second diagonal drift settles, leaving motion to the real chat orbs.
 */
internal class VioletField(private val density: Float) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stipple = Path()
    private var light: RadialGradient? = null
    private var shade: RadialGradient? = null
    private var opacity = 255
    private var phase = 1f
    private var entrance: ValueAnimator? = null
    private val offset = Matrix()
    private val glintRadius = 46f * density
    private val glintShader = RadialGradient(
        0f, 0f, glintRadius, 0x1985dde5, 0x0085dde5, Shader.TileMode.CLAMP,
    )
    private var touchX = 0f
    private var touchY = 0f
    private var touchPhase = 1f
    private var touchFade: ValueAnimator? = null

    fun glintAt(x: Float, y: Float) {
        if (bounds.isEmpty) return
        touchFade?.cancel()
        touchX = x.coerceIn(0f, bounds.width().toFloat())
        touchY = y.coerceIn(0f, bounds.height().toFloat())
        touchPhase = 0f
        touchFade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            addUpdateListener { touchPhase = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }

    fun enter() {
        settle()
        phase = 0f
        entrance = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4000L
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
    }

    fun settle() {
        entrance?.cancel()
        entrance = null
        touchFade?.cancel()
        touchFade = null
        if (phase != 1f || touchPhase != 1f) {
            phase = 1f
            touchPhase = 1f
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        stipple.rewind()
        light = null
        shade = null
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val r = minOf(w * .82f, h * 1.22f).coerceAtLeast(1f)
        light = RadialGradient(
            w * .26f, h * .26f, r, 0x4d713aa0, 0x00713aa0, Shader.TileMode.CLAMP,
        )
        shade = RadialGradient(
            w * .85f, h * .70f, r * .86f, 0x57452261, 0x00452261, Shader.TileMode.CLAMP,
        )
        val pitch = maxOf(1f, 20f * density)
        val radius = maxOf(.5f, .55f * density)
        var y = pitch / 2f
        while (y < h) {
            var x = pitch / 2f
            while (x < w) {
                stipple.addCircle(x, y, radius, Path.Direction.CW)
                x += pitch
            }
            y += pitch
        }
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val checkpoint = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        ink.shader = null
        ink.color = 0xff100d17.toInt()
        ink.alpha = opacity
        canvas.drawRect(0f, 0f, w, h, ink)
        val drift = 1f - phase
        offset.setTranslate(-w * .16f * drift, h * .075f * drift)
        light?.setLocalMatrix(offset)
        ink.shader = light
        canvas.drawRect(0f, 0f, w, h, ink)
        offset.setTranslate(w * .12f * drift, -h * .09f * drift)
        shade?.setLocalMatrix(offset)
        ink.shader = shade
        canvas.drawRect(0f, 0f, w, h, ink)
        ink.shader = null
        ink.color = 0xffd5a4ff.toInt()
        ink.alpha = 25 * opacity / 255
        canvas.drawPath(stipple, ink)
        if (touchPhase < 1f) {
            offset.setTranslate(touchX, touchY)
            glintShader.setLocalMatrix(offset)
            ink.color = android.graphics.Color.WHITE
            ink.shader = glintShader
            ink.alpha = ((1f - touchPhase) * opacity).toInt()
            canvas.drawCircle(touchX, touchY, glintRadius, ink)
            ink.shader = null
        }
        canvas.restoreToCount(checkpoint)
    }

    override fun setAlpha(alpha: Int) { opacity = alpha.coerceIn(0, 255); invalidateSelf() }
    override fun getAlpha() = opacity
    override fun setColorFilter(filter: ColorFilter?) { ink.colorFilter = filter; invalidateSelf() }
    @Deprecated("Legacy Drawable format API")
    override fun getOpacity() = if (opacity == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT
}
