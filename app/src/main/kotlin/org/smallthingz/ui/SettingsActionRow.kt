// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Layout now runs in Kotlin.
package org.smallthingz.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.roundToInt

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
