// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Layout now runs in Kotlin.
package org.smallthingz.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import kotlin.math.roundToInt

open class SettingsToggleRow(context: Context, private val title: View, private val detail: View?,
    private val mark: SettingsSwitchMark, private var onChanged: ((Boolean) -> Unit)?,
) : ViewGroup(context), AutoCloseable {
    private var textStart = 0
    private var switchStart = 0
    private var textHeight = 0
    private var rowDensity = resources.displayMetrics.density
    private var darkTheme: Boolean? = null
    private var leading: View? = null
    private var inputOwner: Any? = null
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        listOfNotNull(title, detail, mark).forEach(::attachSlot)
        bindToggle(mark.checked, mark.isEnabled, mark.dark)
    }

    private fun attachSlot(child: View) {
        child.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(child)
    }

    /** Pass null to release the leading column. An attached decoration reserves its measured size. */
    fun setLeadingView(view: View?) {
        if (view === leading) return
        leading?.let(::removeView)
        leading = view
        view?.let(::attachSlot)
    }

    /** Recycler hosts bind a stable item identity to cancel input spanning an owner change. */
    fun bindInputOwner(identity: Any) {
        if (inputOwner == identity) return
        inputOwner = identity
        cancelActivation()
    }

    private fun cancelActivation() {
        cancelPendingInputEvents()
        if (!isAttachedToWindow) return
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { onTouchEvent(cancel) } finally { cancel.recycle() }
        isPressed = false
    }

    fun bindToggle(checked: Boolean, enabled: Boolean, dark: Boolean, density: Float = resources.displayMetrics.density) {
        if (onChanged == null) return
        isEnabled = enabled
        if (darkTheme != dark) {
            darkTheme = dark
            val ink = NativeSurfaceMaterial.color(context, dark, NativeSurfaceMaterial.NEUTRAL_INK)
            focusPaint.color = NativeSurfaceMaterial.color(context, dark, NativeSurfaceMaterial.FILLED_FILL)
            val overlay = Color.argb(28, Color.red(ink), Color.green(ink), Color.blue(ink))
            background = RippleDrawable(ColorStateList.valueOf(overlay), null, ColorDrawable(Color.WHITE))
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        val changed = checked != mark.checked
        mark.bind(checked, enabled, dark)
        if (changed && isAttachedToWindow) {
            sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
        if (rowDensity != density) { rowDensity = density; requestLayout() }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else .38f
    }

    override fun onInterceptTouchEvent(event: android.view.MotionEvent) = true

    override fun performClick(): Boolean {
        val request = onChanged ?: return false
        if (!isEnabled || !isAttachedToWindow || !isShown) return false
        super.performClick()
        request(!mark.checked)
        return true
    }

    private fun dp(value: Int) = (value * rowDensity).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inset = dp(14)
        val inner = (width - 2 * inset).coerceAtLeast(0)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        mark.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST), unspecified)
        val remaining = (inner - mark.measuredWidth).coerceAtLeast(0)
        val available = (remaining - dp(12)).coerceAtLeast(0)
        val reserved = leading?.let { icon ->
            val side = minOf(dp(24), available)
            val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            icon.measure(exact, exact)
            minOf(available, side + dp(12))
        } ?: 0
        textStart = inset + reserved
        switchStart = inset + remaining
        val textSpec = MeasureSpec.makeMeasureSpec(available - reserved, MeasureSpec.EXACTLY)
        title.measure(textSpec, unspecified)
        val description = detail?.takeIf { it.visibility != GONE }
        description?.measure(textSpec, unspecified)
        textHeight = title.measuredHeight + (description?.let { dp(2) + it.measuredHeight } ?: 0)
        val desiredHeight = maxOf(dp(64), 2 * dp(8) + maxOf(textHeight, mark.measuredHeight))
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        fun center(childHeight: Int) = ((height - childHeight) / 2f).roundToInt()
        val textTop = center(textHeight)
        placeFromStart(title, textStart, textTop)
        detail?.let {
            if (it.visibility == GONE) it.layout(0, 0, 0, 0)
            else placeFromStart(it, textStart, textTop + title.measuredHeight + dp(2))
        }
        placeFromStart(mark, switchStart, center(mark.measuredHeight))
        leading?.let { placeFromStart(it, dp(14), center(it.measuredHeight)) }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (isFocused && isEnabled) {
            val inset = 4f * rowDensity
            val thickness = 3f * rowDensity
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - inset - thickness else inset
            val halfHeight = minOf(12f * rowDensity, height / 2f)
            canvas.drawRoundRect(x, height / 2f - halfHeight, x + thickness, height / 2f + halfHeight,
                thickness / 2, thickness / 2, focusPaint)
        }
    }

    override fun onInitializeAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        event.className = "android.widget.Switch"
        event.isChecked = mark.checked
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = mark.checked
        if (contentDescription.isNullOrBlank()) {
            info.text = listOfNotNull(title, detail).filter { it.visibility == VISIBLE }.mapNotNull {
                if (it is TextView) it.text else it.contentDescription ?: it.createAccessibilityNodeInfo()?.let { node ->
                    try { node.text ?: node.contentDescription } finally {
                        @Suppress("DEPRECATION")
                        if (android.os.Build.VERSION.SDK_INT < 33) node.recycle()
                    }
                }
            }.filter { it.isNotBlank() }.joinToString(", ")
        }
    }

    override fun close() {
        cancelActivation()
        onChanged = null
        isEnabled = false
        isFocusable = false
        isClickable = false
    }
}
