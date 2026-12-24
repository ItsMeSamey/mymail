// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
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
import android.widget.ImageButton
import kotlin.math.roundToInt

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
