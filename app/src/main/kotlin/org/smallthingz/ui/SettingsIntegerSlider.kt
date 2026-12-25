// Adapted from SmallThingz/native-ui-components 7344e44 (Apache-2.0).
package org.smallthingz.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageButton
import android.widget.SeekBar
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeDiscreteSliderStyle

/** AndroidX owns range accessibility and persistence. A cancelled gesture restores its starting value. */
class SettingsIntegerSlider(context: Context, private val lightThemeAttribute: Int) : SeekBar(context), AutoCloseable {
    private val style = NativeDiscreteSliderStyle.Default
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density get() = resources.displayMetrics.density
    private val rtl get() = layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val available get() = (width - paddingLeft - paddingRight).coerceAtLeast(0)
    private val span get() = max.toLong() - min
    private val thumbWidth get() = ((if (dragging) style.grabbedThumbWidthDp else style.thumbWidthDp) * density)
        .roundToInt().coerceIn(0, available)
    private var pointer = -1
    private var captureStartValue = 0
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var retired = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var listener: OnSeekBarChangeListener? = null
    private var mutedProgress = false
    private var ink = NativeReaderPalette.resolve(context, NativeSurfaceMaterial.isDark(context, lightThemeAttribute))
    val isUserInteractionActive get() = pointer >= 0
    var onInteractionFinished: ((Boolean) -> Unit)? = null

    init {
        isFocusable = true
        filterTouchesWhenObscured = true
        minimumHeight = (48 * resources.displayMetrics.density).roundToInt()
        super.setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (!mutedProgress) listener?.onProgressChanged(this@SettingsIntegerSlider, value, fromUser)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    override fun setOnSeekBarChangeListener(next: OnSeekBarChangeListener?) { listener = next }

    fun bindAppearance() {
        ink = NativeReaderPalette.resolve(context, NativeSurfaceMaterial.isDark(context, lightThemeAttribute))
        invalidate()
    }

    private fun requestValue(value: Long) {
        val next = value.coerceIn(min.toLong(), max.toLong()).toInt()
        if (next == progress) return
        mutedProgress = true
        try { setProgress(next, false) } finally { mutedProgress = false }
        listener?.onProgressChanged(this, progress, true)
    }

    private fun requestAt(x: Float) {
        val track = available - thumbWidth
        if (track <= 0 || span <= 0 || pointer < 0 || !x.isFinite()) return
        val logical = if (rtl) width - paddingRight - x else x - paddingLeft
        val fraction = ((logical - thumbWidth / 2.0) / track).coerceIn(0.0, 1.0)
        // On an exact tie, pointer snapping chooses the earlier tick.
        requestValue(min + ceil(fraction * span - .5).toLong())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidthAndState, resolveSizeAndState(
            maxOf(measuredHeight, (48 * resources.displayMetrics.density).roundToInt()), heightMeasureSpec, 0))
    }

    override fun onDraw(canvas: Canvas) {
        if (span <= 0 || available <= 0) return super.onDraw(canvas)
        val saved = canvas.save()
        canvas.translate(paddingLeft.toFloat(), 0f)
        val trackWidth = available - thumbWidth
        val trackHeight = (style.trackHeightDp * density).roundToInt()
        val fraction = (progress.toLong() - min).toDouble() / span
        val corner = minOf(trackHeight / 2, trackWidth / 2)
        val position = when (progress) {
            min -> 0
            max -> trackWidth
            else -> corner + ((trackWidth - 2 * corner) * fraction).roundToInt()
        }
        val thumbLeft = (if (rtl) trackWidth - position else position).toFloat()
        val thumbRight = thumbLeft + thumbWidth
        val thumbTop = (height - style.thumbHeightDp * density) / 2f
        val thumbBottom = height - thumbTop
        val left = thumbWidth / 2f
        val top = (height - trackHeight) / 2f
        val right = left + trackWidth
        val bottom = height - top
        val radius = trackHeight / 2f
        val gap = style.thumbGapDp * density
        paint.alpha = if (isEnabled) 255 else 97
        fun track(start: Float, end: Float, color: Int) {
            if (end > start) {
                paint.color = color
                paint.alpha = if (isEnabled) 255 else 97
                canvas.drawRoundRect(start, top, end, bottom, radius, radius, paint)
            }
        }
        track(left, thumbLeft - gap, if (rtl) ink.outlineVariant else ink.primary)
        track(thumbRight + gap, right, if (rtl) ink.primary else ink.outlineVariant)
        val startCenter = left + radius
        val endCenter = right - radius
        val thumb = (thumbLeft + thumbRight) / 2f
        // When adjacent integer ticks cover the same pixels, draw just one sample per diameter.
        val tickRadius = style.tickRadiusDp * density
        val sampleCount = minOf(span, ((endCenter - startCenter) / (2 * tickRadius)).toLong().coerceAtLeast(1)).toInt()
        for (i in 0..sampleCount) {
            val x = startCenter + (endCenter - startCenter) * i / sampleCount
            if (x > thumbLeft - gap && x < thumbRight + gap) continue
            val active = if (rtl) x > thumb else x < thumb
            paint.color = if (active) ink.background else ink.primary
            paint.alpha = if (isEnabled) 255 else 97
            canvas.drawCircle(x, (top + bottom) / 2f, tickRadius, paint)
        }
        paint.color = ink.primary
        paint.alpha = if (isEnabled) 255 else 97
        val halfThumb = (thumbRight - thumbLeft) / 2f
        canvas.drawRoundRect(thumbLeft, thumbTop, thumbRight, thumbBottom,
            halfThumb, halfThumb, paint)
        if (isFocused && isEnabled) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * resources.displayMetrics.density
            val ring = paint.strokeWidth * 1.5f
            canvas.drawRoundRect(thumbLeft - ring, thumbTop - ring, thumbRight + ring, thumbBottom + ring,
                halfThumb + ring, halfThumb + ring, paint)
            paint.style = Paint.Style.FILL
        }
        canvas.restoreToCount(saved)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled || retired || !hasWindowFocus()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelCapture()
                if (!isAttachedToWindow || span <= 0 || available <= thumbWidth) return false
                captureStartValue = progress
                pointer = e.getPointerId(0)
                downX = e.x
                downY = e.y
                isPressed = true
                requestFocus()
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> { cancelCapture(); return true }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val index = e.findPointerIndex(pointer)
                if (index < 0) return false
                val x = e.getX(index)
                if (!dragging && abs(e.getY(index) - downY) > slop && abs(e.getY(index) - downY) > abs(x - downX)) {
                    cancelCapture()
                    return false
                }
                if (!dragging && abs(x - downX) > slop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    listener?.onStartTrackingTouch(this)
                }
                if (dragging) requestAt(x)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (!dragging) {
                        listener?.onStartTrackingTouch(this)
                        requestAt(downX)
                        performClick()
                    }
                    finishCapture(cancelled = false)
                }
                invalidate()
                return true
            }
        }
        return false
    }

    private fun finishCapture(cancelled: Boolean) {
        if (pointer < 0) return
        val tracked = dragging
        pointer = -1
        dragging = false
        isPressed = false
        parent?.requestDisallowInterceptTouchEvent(false)
        if (cancelled && tracked && progress != captureStartValue) {
            setProgress(captureStartValue, false)
        }
        if (tracked || !cancelled) listener?.onStopTrackingTouch(this)
        onInteractionFinished?.invoke(cancelled)
        invalidate()
    }

    private fun cancelCapture() = finishCapture(cancelled = true)

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onKeyDown(keyCode: Int, e: KeyEvent): Boolean {
        if (!isEnabled || retired || !isAttachedToWindow || span <= 0) return false
        val direction = if (rtl) -1L else 1L
        val increment = keyProgressIncrement.coerceAtLeast(1) * direction
        val page = (span / 10).coerceIn(1L, 10L)
        val next = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> progress - increment
            KeyEvent.KEYCODE_DPAD_RIGHT -> progress + increment
            KeyEvent.KEYCODE_DPAD_UP -> progress + direction
            KeyEvent.KEYCODE_DPAD_DOWN -> progress - direction
            KeyEvent.KEYCODE_MOVE_HOME -> min.toLong()
            KeyEvent.KEYCODE_MOVE_END -> max.toLong()
            KeyEvent.KEYCODE_PAGE_UP -> progress - page
            KeyEvent.KEYCODE_PAGE_DOWN -> progress + page
            else -> return super.onKeyDown(keyCode, e)
        }
        requestValue(next)
        return true
    }

    override fun setEnabled(value: Boolean) { if (!value) cancelCapture(); super.setEnabled(value) }
    override fun onWindowFocusChanged(value: Boolean) { if (!value) cancelCapture(); super.onWindowFocusChanged(value) }
    override fun onDetachedFromWindow() { cancelCapture(); super.onDetachedFromWindow() }
    override fun close() { retired = true; cancelCapture(); listener = null; onInteractionFinished = null }
}

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** One platform activation and accessibility target around a caller-provided drawable. */
open class ToolbarIconAction(
    context: Context,
    icon: Drawable?,
    description: CharSequence,
    private val lightThemeAttribute: Int,
) : ImageButton(context, null, 0) {
    private val frame = IntArray(7)
    private var ripple: RippleDrawable? = null
    private var ink: Int? = null
    private var hostInk: Int? = null
    private var glyphSource: Drawable? = null
    private var glyphSizeDp: Float? = null
    private var motionEnabled = false

    init {
        background = null
        stateListAnimator = null
        setDefaultFocusHighlightEnabled(false)
        contentDescription = description
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        scaleType = ScaleType.FIT_XY
        bindGlyph(icon)
        isFocusable = true
        refreshAppearance()
    }

    /** Keeps the activation view when its glyph changes or a sibling paints the avatar. */
    fun bindGlyph(icon: Drawable?, sizeDp: Float? = null) {
        require(sizeDp == null || sizeDp.isFinite() && sizeDp >= 0f)
        if (glyphSource !== icon) {
            glyphSource = icon
            val drawable = icon?.let { it.constantState?.newDrawable(resources, context.theme) ?: it }
            setImageDrawable(drawable?.mutate())
        }
        if (glyphSizeDp != sizeDp) {
            glyphSizeDp = sizeDp
            requestLayout()
        }
    }

    /** Uses contrast-qualified ink supplied by the actual painted toolbar surface. */
    fun bindInk(color: Int) {
        if (hostInk != color) {
            hostInk = color
            refreshAppearance()
        }
    }

    fun bindAction(enabled: Boolean, onActivate: () -> Unit) {
        isEnabled = enabled
        isFocusable = enabled
        setOnClickListener { if (isEnabled) onActivate() }
        isClickable = enabled
        refreshAppearance()
    }

    override fun performClick(): Boolean = isEnabled && isAttachedToWindow && isShown && super.performClick()

    fun cancelInput() {
        val cancel = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            super.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        cancelPendingInputEvents()
        keyDispatcherState?.reset(this)
        isPressed = false
        jumpDrawablesToCurrentState()
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled && isEnabled && ink != null) cancelInput()
        super.setEnabled(enabled)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (ink != null && ValueAnimator.areAnimatorsEnabled() != motionEnabled) refreshAppearance()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                for (i in 0 until event.pointerCount) {
                    if (event.getX(i) !in 0f..width.toFloat() || event.getY(i) !in 0f..height.toFloat()) {
                        cancelInput()
                        return true
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }

    // ImageButton already handles Enter and D-pad. Give Space the same platform press tracking.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        super.onKeyDown(if (keyCode == KeyEvent.KEYCODE_SPACE && event.hasNoModifiers()) KeyEvent.KEYCODE_DPAD_CENTER else keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        super.onKeyUp(if (keyCode == KeyEvent.KEYCODE_SPACE && event.hasNoModifiers()) KeyEvent.KEYCODE_DPAD_CENTER else keyCode, event)

    private fun refreshAppearance() {
        val material = NativeSurfaceMaterial
        val color = hostInk ?: material.color(context,
            material.isDark(context, lightThemeAttribute), material.NEUTRAL_INK)
        val animate = ValueAnimator.areAnimatorsEnabled()
        if (color == ink && animate == motionEnabled) return
        ink = color
        motionEnabled = animate
        fun alpha(value: Int) = (color and 0x00ffffff) or (value shl 24)
        imageTintList = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(alpha(97), color))
        val highlights = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), ColorDrawable(Color.TRANSPARENT))
            if (!animate) addState(intArrayOf(android.R.attr.state_pressed), StateInk(alpha(26)))
            addState(intArrayOf(android.R.attr.state_focused), StateInk(alpha(26)))
            addState(intArrayOf(android.R.attr.state_hovered), StateInk(alpha(20)))
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        ripple = if (animate) PressRipple(alpha(26)).also { it.radius = frame[6] } else null
        foreground = ripple?.let { LayerDrawable(arrayOf<Drawable>(highlights, it)) } ?: highlights
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) refreshAppearance() else cancelInput()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureFrame(widthMeasureSpec, heightMeasureSpec, resources.displayMetrics.density, frame)
        applyFrame()
        setMeasuredDimension(frame[0], frame[1])
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != frame[0] || h != frame[1]) {
            measureFrame(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY), resources.displayMetrics.density, frame)
            applyFrame()
        }
    }

    private fun applyFrame() {
        val sizeDp = glyphSizeDp
        if (sizeDp == null) {
            setPadding(frame[2], frame[3], frame[0] - frame[4], frame[1] - frame[5])
        } else {
            val side = (sizeDp * resources.displayMetrics.density).roundToInt()
                .coerceIn(0, minOf(frame[0], frame[1]))
            val left = ((frame[0] - side) / 2f).roundToInt()
            val top = ((frame[1] - side) / 2f).roundToInt()
            setPadding(left, top, frame[0] - side - left, frame[1] - side - top)
        }
        ripple?.radius = frame[6]
    }

    private fun measureFrame(width: Int, height: Int, density: Float, out: IntArray) {
        val target = (48 * density).roundToInt()
        val icon = (23 * density).roundToInt()
        val w = resolveSize(target, width)
        val h = resolveSize(target, height)
        val glyphWidth = minOf(icon, w)
        val glyphHeight = minOf(icon, h)
        out[0] = w
        out[1] = h
        out[2] = ((w - glyphWidth) / 2f).roundToInt()
        out[3] = ((h - glyphHeight) / 2f).roundToInt()
        out[4] = out[2] + glyphWidth
        out[5] = out[3] + glyphHeight
        out[6] = (kotlin.math.hypot(w.toFloat(), h.toFloat()) / 2 + 10 * density).roundToInt()
    }

    // Use the same clipped Canvas paint as the toolbar surface. ColorDrawable's rectangle
    // uses a different compositing path on API 28 for semi-transparent foreground ink.
    private inner class StateInk(argb: Int) : ColorDrawable(argb) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = argb
        }
        override fun draw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipRect(bounds)
            canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), frame[6].toFloat(), paint)
            canvas.restoreToCount(save)
        }
    }

    // Focus and hover already have a state layer. Only route press state into the bounded ripple.
    private class PressRipple(color: Int) : RippleDrawable(ColorStateList.valueOf(color), null, ColorDrawable(Color.WHITE)) {
        override fun onStateChange(states: IntArray): Boolean {
            val pressed = android.R.attr.state_pressed in states && android.R.attr.state_enabled in states
            return super.onStateChange(if (pressed) PRESSED else RESTING)
        }
        companion object {
            private val PRESSED = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed)
            private val RESTING = intArrayOf()
        }
    }
}
