// Adapted from SmallThingz/native-ui-components 7344e44 (Apache-2.0).
package org.smallthingz.ui

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import smallthingz.ui.animation.ColorTransition
import smallthingz.ui.animation.core.CubicBezierEasing

/** Android supplies visibility, frame times, a Canvas and localized state wording. */
class CircularProgressView(context: Context, color: Int, private val statusResource: Int) :
    View(context), Choreographer.FrameCallback {
    private val scheduler = Choreographer.getInstance()
    private val ink = ColorTransition(intArrayOf(color))
    private var elapsedNanos = 0.0
    private var previousFrame: Long? = null
    private var rotationDegrees = 0f
    private var sweepDegrees = 36f
    private val oval = RectF()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val arc = Path()
    private val coverage = Path()
    private var targetColor = color
    private var grainAlpha = 0
    private var attached = false
    private var observing = false
    private var scale = 1f
    private var presentationActive = true
    private var framePosted = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (observing) {
                readScale()
                update()
            }
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = false
        if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
    }

    fun setColor(value: Int) {
        if (targetColor == value) return
        targetColor = value
        ink.retarget(intArrayOf(value), System.nanoTime(), if (observing) scale else 0f)
        update()
    }

    fun setGrainAlpha(value: Int) {
        require(value in 0..255)
        if (grainAlpha == value) return
        grainAlpha = value
        update()
    }

    fun setPresentationActive(active: Boolean) {
        if (presentationActive == active) return
        presentationActive = active
        update()
    }

    /** A new task sharing a recycled host starts at its own initial pose. */
    fun resetForNewOwner() {
        previousFrame = null
        elapsedNanos = 0.0
        rotationDegrees = 0f
        sweepDegrees = 36f
        ink.snapToTarget()
        update()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        // Keep the retained pose until the first new frame.
        previousFrame = null
        elapsedNanos = 0.0
        update()
    }

    override fun onDetachedFromWindow() {
        attached = false
        setScheduled(false)
        observeScale(false)
        ink.snapToTarget()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        update()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        update()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        update()
    }

    private fun readScale() {
        val setting = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        scale = if (setting.isFinite() && setting >= 0f) setting else 1f
    }

    private fun observeScale(active: Boolean) {
        if (observing == active) return
        observing = active
        if (active) {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
            readScale()
        } else context.contentResolver.unregisterContentObserver(observer)
    }

    private fun setScheduled(active: Boolean) {
        if (framePosted == active) return
        framePosted = active
        if (active) scheduler.postFrameCallback(this) else scheduler.removeFrameCallback(this)
    }

    private fun update(now: Long = System.nanoTime(), tick: Boolean = false) {
        if (!attached) return
        val active = presentationActive && isShown && windowVisibility == VISIBLE && width > 0 && height > 0
        observeScale(active)
        if (!active) {
            ink.snapToTarget()
        } else if (scale == 0f) {
            previousFrame = null
            elapsedNanos = 0.0
            rotationDegrees = 1440f
            sweepDegrees = .87f * 360f
            ink.snapToTarget()
        } else if (tick) {
            ink.frame(now, scale)
            previousFrame?.let { elapsedNanos += (now - it).coerceAtLeast(0).toDouble() / scale }
            previousFrame = now
            val ms = (elapsedNanos % 6_000_000_000.0 / 1_000_000).toFloat()
            val quarter = (ms / 1500f).toInt()
            val turn = ((ms % 1500f) / 300f).coerceAtMost(1f)
            val extra = if (quarter == 0) turnEasing.transform(turn) else turn
            rotationDegrees = ms * .18f + (quarter + extra) * 90f
            val progress = if (ms < 3000f) ms / 3000f else 1f - shrinkEasing.transform((ms - 3000f) / 3000f)
            sweepDegrees = (.1f + .77f * progress) * 360f
        }
        setScheduled(active && scale > 0f)
        invalidate()
    }

    override fun doFrame(frameTimeNanos: Long) {
        framePosted = false
        update(frameTimeNanos, true)
    }

    override fun onDraw(canvas: Canvas) {
        val inset = resources.displayMetrics.density
        // The released indicator uses the width for both dimensions, even in a nonsquare host.
        oval.set(inset, inset, width - inset, width - inset)
        stroke.color = ink.color(0)
        if (oval.isEmpty || stroke.alpha == 0) return
        val save = canvas.save()
        canvas.rotate(rotationDegrees, width / 2f, height / 2f)
        stroke.strokeWidth = 2f * inset
        canvas.drawArc(oval, 0f, sweepDegrees, false, stroke)
        val alpha = (stroke.alpha * grainAlpha + 127) / 255
        if (alpha > 0) {
            if (grain.shader == null) grain.shader = NativeSurfaceMaterial.grainShader()
            arc.rewind()
            arc.addArc(oval, 0f, sweepDegrees)
            coverage.rewind()
            if (stroke.getFillPath(arc, coverage)) {
                grain.alpha = alpha
                canvas.drawPath(coverage, grain)
            }
        }
        canvas.restoreToCount(save)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.ProgressBar"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.rangeInfo = null
        AccessibilityNodeInfoCompat.wrap(info).stateDescription = resources.getString(statusResource)
    }

    private companion object {
        val turnEasing = CubicBezierEasing(.05f, .7f, .1f, 1f)
        val shrinkEasing = CubicBezierEasing(.2f, 0f, 0f, 1f)
    }
}
