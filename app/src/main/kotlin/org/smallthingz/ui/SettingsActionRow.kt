// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Layout now runs in Kotlin.
package org.smallthingz.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import kotlin.math.roundToInt
import smallthingz.ui.animation.ColorTransition
import smallthingz.ui.animation.core.CubicBezierEasing

/** A preference action or a read-only title and detail. Android owns shaping and activation. */
class SettingsActionRow(context: Context, private val lightThemeAttribute: Int) : ViewGroup(context) {
    private val style = ChoiceStyle(context, lightThemeAttribute)
    private val title = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_TITLE, lightThemeAttribute)
    private val detail = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, lightThemeAttribute)
    private val lines = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(title, LinearLayout.LayoutParams(-1, -2))
        addView(detail, LinearLayout.LayoutParams(-1, -2))
    }
    private val leading = ImageView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    val sectionSideInset get() = (16 * resources.displayMetrics.density).toInt()
    val sectionGap get() = (8 * resources.displayMetrics.density).toInt()
    val titleView get() = title
    val detailView get() = detail
    private val accessory = FrameLayout(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastConfig: Configuration? = null
    private var lastDark = false
    private var leadingWidth = 0
    private var topHeight = 0
    private var contentHeight = 0
    private var stacked = false
    private val hasAccessory get() = accessory.getChildAt(0)?.visibility == VISIBLE
    private var first = true
    private var last = true
    private var activate: (() -> Unit)? = null

    init {
        filterTouchesWhenObscured = true
        setOnClickListener { activate?.invoke() }
        isClickable = false
        isFocusable = false
        addView(lines)
        addView(leading)
        addView(accessory)
        refreshMaterial()
    }

    fun bind(caption: CharSequence, detail: CharSequence?, icon: Drawable?, onClick: (() -> Unit)? = null) {
        refreshMaterial()
        title.setLabel(caption)
        this.detail.setLabel(detail ?: "")
        this.detail.visibility = if (detail.isNullOrEmpty()) GONE else VISIBLE
        leading.setImageDrawable(icon)
        leading.visibility = if (icon == null) GONE else VISIBLE
        activate = onClick
        isClickable = onClick != null
        isFocusable = isClickable
        importantForAccessibility = if (isClickable) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        lines.importantForAccessibility = if (isClickable) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_NO
        contentDescription = if (isClickable) listOfNotNull(caption, detail).filter { it.isNotBlank() }.joinToString(", ") else null
    }

    fun setAccessory(view: View, params: FrameLayout.LayoutParams) {
        accessory.removeAllViews()
        accessory.addView(view, params)
    }

    fun setEdges(first: Boolean, last: Boolean) {
        if (this.first == first && this.last == last) return
        this.first = first
        this.last = last
        paintSurface()
    }

    private fun paintSurface() {
        background = RippleDrawable(ColorStateList.valueOf((style.ink and 0xffffff) or 0x24000000),
            ChoiceSurface(style, first, last, false), null)
    }

    fun refreshMaterial() {
        val config = resources.configuration
        val dark = NativeSurfaceMaterial.isDark(context, lightThemeAttribute)
        if (lastDark == dark && lastConfig == config) return
        lastDark = dark
        lastConfig = Configuration(config)
        style.refresh()
        title.refreshAppearance()
        detail.refreshAppearance()
        leading.imageTintList = ColorStateList.valueOf(style.muted)
        paintSurface()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!isEnabled || (!isFocused && !isSelected)) return
        val widthPx = style.dp(3).toFloat()
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - style.dp(4) - widthPx else style.dp(4).toFloat()
        val half = minOf(style.dp(12).toFloat(), height / 2f)
        accent.color = style.ink
        canvas.drawRoundRect(left, height / 2f - half, left + widthPx, height / 2f + half, widthPx / 2, widthPx / 2, accent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshMaterial()
        requestLayout()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        for (index in 0 until childCount) getChildAt(index).alpha = if (enabled) 1f else .38f
    }

    override fun performClick(): Boolean {
        if (!isEnabled || !isShown || !isAttachedToWindow) return false
        return super.performClick()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SPACE && isClickable && isEnabled && event.hasNoModifiers()) {
            if (event.repeatCount == 0) event.startTracking()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SPACE && event.isTracking && !event.isCanceled) return performClick()
        return super.onKeyUp(keyCode, event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (isClickable) info.className = "android.widget.Button"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val bounded = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        val inset = style.dp(16)
        val gap = style.dp(12)
        val available = (MeasureSpec.getSize(widthMeasureSpec) - 2 * inset).coerceAtLeast(0)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val hasIcon = leading.visibility != GONE
        if (hasIcon) {
            val side = if (bounded) minOf(style.dp(24), available) else style.dp(24)
            val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            leading.measure(exact, exact)
        }
        leadingWidth = if (hasIcon) leading.measuredWidth + gap else 0
        val trailing = hasAccessory
        if (trailing) {
            val mode = if (bounded) MeasureSpec.AT_MOST else MeasureSpec.UNSPECIFIED
            accessory.measure(MeasureSpec.makeMeasureSpec(available, mode), unspecified)
        }

        // Move the accessory below the label before large type loses its wrapping column.
        val remaining = available - leadingWidth
        val minimumText = (style.dp(112) * resources.configuration.fontScale.coerceAtLeast(1f)).roundToInt()
        stacked = bounded && trailing && remaining - accessory.measuredWidth - gap < minimumText
        val inlineWidth = if (trailing && !stacked) accessory.measuredWidth + gap else 0
        val textWidth = (remaining - inlineWidth).coerceAtLeast(0)
        val textMode = if (bounded) MeasureSpec.EXACTLY else MeasureSpec.UNSPECIFIED
        lines.measure(MeasureSpec.makeMeasureSpec(textWidth, textMode), unspecified)
        topHeight = maxOf(
            lines.measuredHeight,
            if (hasIcon) leading.measuredHeight else 0,
            if (trailing && !stacked) accessory.measuredHeight else 0,
        )
        contentHeight = topHeight + if (stacked) gap + accessory.measuredHeight else 0
        val leadingText = leadingWidth + lines.measuredWidth
        val contentWidth = if (stacked) maxOf(leadingText, accessory.measuredWidth) else leadingText + inlineWidth
        setMeasuredDimension(
            resolveSizeAndState(2 * inset + contentWidth, widthMeasureSpec, 0),
            resolveSizeAndState(maxOf(style.dp(56), 2 * style.dp(10) + contentHeight), heightMeasureSpec, 0),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val inset = style.dp(16)
        val contentTop = maxOf(style.dp(10), (height - contentHeight) / 2)
        fun center(child: View) = contentTop + (topHeight - child.measuredHeight) / 2
        if (leading.visibility != GONE) placeFromStart(leading, inset, center(leading))
        else leading.layout(0, 0, 0, 0)
        placeFromStart(lines, inset + leadingWidth, center(lines))
        if (hasAccessory) {
            val y = if (stacked) contentTop + contentHeight - accessory.measuredHeight else center(accessory)
            placeFromStart(accessory, width - inset - accessory.measuredWidth, y)
        } else {
            accessory.layout(0, 0, 0, 0)
        }
    }
}

internal fun ViewGroup.placeFromStart(child: View, start: Int, y: Int) {
    val x = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
    child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
}

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** Each event returns the current row, -1 on discard/no change, or -(changed ordinal + 2). */
interface NativeChoiceSession {
    fun event(input: Int, argument: Int): Int
    fun viewport(above: Int, below: Int): Long
}

/** The SDK-owned session accepts native Back/Escape sequencing and uses the standard viewport. */
internal interface RetainedChoiceSession : NativeChoiceSession

internal object ChoiceInput {
    const val STEP = 1
    const val BROWSE = 2
    const val CONFIRM = 3
    const val DISMISS = 4
    const val CANCEL = 5
    const val ARM = 6
    const val RELEASE = 7
    const val KEY_CANCEL = 8
    const val DISARM = 9
    const val DISMISS_DOWN = 10
    const val DISMISS_UP = 11
    const val DISMISS_KEY_CANCEL = 12
}

// Adapted from SmallThingz/native-ui-components 7344e44 (Apache-2.0).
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

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
object NativeMailChoice {
    @JvmStatic
    fun open(count: Int, selected: Int): NativeChoiceSession {
        require(count in 1..65535 && selected in -1 until count && (count > 1 || selected < 0)) {
            "Invalid choice count or selection"
        }
        return NativeDateChoice(count, selected)
    }
}
