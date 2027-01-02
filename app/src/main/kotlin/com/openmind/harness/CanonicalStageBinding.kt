package com.openmind.harness

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver

/** Secondary native workspace roots share the exact chat Drawable and only animate while visible. */
internal fun View.installCanonicalStage() {
    if (background is PurpleStage) return
    val binding = CanonicalStageBinding(this)
    val padding = intArrayOf(paddingLeft,paddingTop,paddingRight,paddingBottom)
    background = binding.stage
    setPadding(padding[0],padding[1],padding[2],padding[3])
    addOnAttachStateChangeListener(binding)
    if (isAttachedToWindow) binding.onViewAttachedToWindow(this)
}

/** Leave Material dialog window, frame, insets, secure flag and all controls intact. */
internal fun AlertDialog.withCanonicalStage(): AlertDialog {
    window?.findViewById<View>(android.R.id.content)?.installCanonicalStage()
    return this
}

private class CanonicalStageBinding(private val host: View) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener,
    ViewTreeObserver.OnGlobalLayoutListener {
    private val handler = Handler(Looper.getMainLooper())
    val stage = PurpleStage(::reconcile)
    private var attached = false
    private var tree: ViewTreeObserver? = null
    private var processMotion: AutoCloseable? = null
    private var pendingScaleChecks = 0
    private val scaleRecheck = Runnable { reconcile() }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = sync()
    }

    private fun sync() {
        handler.removeCallbacks(scaleRecheck)
        pendingScaleChecks = if (Build.VERSION.SDK_INT < 33) 16 else 0
        reconcile()
    }
    private fun reconcile() {
        val eligible = attached && host.isShown && host.windowVisibility == View.VISIBLE &&
            host.hasWindowFocus() &&
            Settings.Global.getFloat(host.context.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f
        val processEnabled = ValueAnimator.areAnimatorsEnabled()
        stage.motion(eligible && processEnabled)
        handler.removeCallbacks(scaleRecheck)
        if(eligible && !processEnabled && pendingScaleChecks > 0) {
            pendingScaleChecks--
            handler.postDelayed(scaleRecheck,50)
        } else pendingScaleChecks = 0
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) = sync()
    override fun onGlobalLayout() = reconcile()

    override fun onViewAttachedToWindow(v: View) {
        if (attached) return
        attached = true
        tree = host.viewTreeObserver.also {
            it.addOnWindowFocusChangeListener(this)
            it.addOnGlobalLayoutListener(this)
        }
        host.context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer)
        if (Build.VERSION.SDK_INT >= 33) processMotion = MotionChange(::reconcile)
        sync()
    }

    override fun onViewDetachedFromWindow(v: View) {
        if (!attached) return
        attached = false
        pendingScaleChecks = 0
        handler.removeCallbacks(scaleRecheck)
        processMotion?.close(); processMotion = null
        tree?.takeIf { it.isAlive }?.let {
            it.removeOnWindowFocusChangeListener(this)
            it.removeOnGlobalLayoutListener(this)
        }
        tree = null
        host.context.contentResolver.unregisterContentObserver(observer)
        stage.motion(false)
    }

    @android.annotation.TargetApi(33)
    private class MotionChange(sync: () -> Unit) : AutoCloseable {
        private val main = Handler(Looper.getMainLooper())
        @Volatile private var closed = false
        private val check = Runnable { if (!closed) sync() }
        private val listener = ValueAnimator.DurationScaleChangeListener {
            if (!closed) { main.removeCallbacks(check); main.post(check) }
        }
        init { ValueAnimator.registerDurationScaleChangeListener(listener) }
        override fun close() {
            closed = true
            ValueAnimator.unregisterDurationScaleChangeListener(listener)
            main.removeCallbacks(check)
        }
    }
}
