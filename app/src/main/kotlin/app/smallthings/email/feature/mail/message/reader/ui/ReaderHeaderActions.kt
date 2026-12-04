package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import androidx.appcompat.widget.TooltipCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import smallthingz.ui.controls.ControlStyle

/** Keeps the subject actions together in reading order, wrapping whole controls in narrow panes. */
class ReaderHeaderActions(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        bindMessages(false, emptyList()) { }
        bindImages(false, false) { }
    }

    internal fun bindMessages(
        active: Boolean,
        replies: List<ReplyAction>,
        activate: (View) -> Unit,
    ) {
        val focusedId = findFocus()?.id
        for (id in messageActionIds) findViewById<View>(id)?.let(::retire)
        LayoutInflater.from(context).inflate(R.layout.reader_header_message_actions, this, true)
        findViewById<View>(R.id.show_pictures)?.let(::bringChildToFront)
        val ui = context.reverbUiEnvironment()
        val controls = ControlStyle(context, ui.colors.pageControls)
        for (id in messageActionIds) {
            val button = findViewById<ImageButton>(id)
            val enabled = active && (id != R.id.reader_header_reply || replies.isNotEmpty())
            button.bindIcon(controls, ui.colors.primary)
            button.enableAction(enabled, activate)
            if (enabled && focusedId == button.id) button.requestFocus()
        }
    }

    internal fun bindImages(
        show: Boolean,
        enabled: Boolean,
        showing: Boolean = false,
        sameBody: Boolean = false,
        activate: (View) -> Unit,
    ) {
        val old = findViewById<View>(R.id.show_pictures)
        val wasFocused = old?.hasFocus() == true
        val restoreAccessibilityFocus = sameBody && old?.isAccessibilityFocused == true
        if (old != null) retire(old)
        val button = LayoutInflater.from(context).inflate(R.layout.reader_header_images, this, false) as ImageButton
        if (showing) {
            button.setImageResource(R.drawable.ic_reader_hide_images)
            button.contentDescription = context.getString(R.string.message_view_hide_remote_images_action)
        }
        addView(button)
        val ui = context.reverbUiEnvironment()
        val controls = ControlStyle(context, ui.colors.pageControls)
        button.bindIcon(controls, ui.colors.primary)
        button.visibility = if (show) VISIBLE else GONE
        button.enableAction(enabled, activate)
        if (enabled && wasFocused) button.requestFocus()
        if (show && enabled && restoreAccessibilityFocus) {
            button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun ImageButton.bindIcon(controls: ControlStyle, tint: Int) {
        backgroundTintList = null
        background = controls.background()
        imageTintList = controls.foregroundStates(normal = tint, selected = tint)
        TooltipCompat.setTooltipText(this, contentDescription)
    }

    private fun View.enableAction(enabled: Boolean, activate: (View) -> Unit) {
        if (enabled) setOnClickListener { activate(it) }
        isEnabled = enabled
        isClickable = enabled
        isFocusable = enabled
        importantForAccessibility = if (enabled) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun retire(button: View) {
        button.cancelPendingInputEvents()
        button.setOnClickListener(null)
        button.enableAction(false) { }
        removeView(button)
    }

    override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(attrs: AttributeSet) = LayoutParams(context, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val badge = findViewById<android.widget.TextView>(R.id.account_name)
        if (badge != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val limit = (MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd).coerceAtLeast(2) / 2
            if (badge.maxWidth != limit) badge.maxWidth = limit
        }
        measureChildren(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val naturalWidth = (0 until childCount).sumOf { index ->
            getChildAt(index).let { if (it.visibility == GONE) 0 else it.measuredWidth }
        } + paddingLeft + paddingRight
        val width = resolveSize(naturalWidth, widthMeasureSpec)
        val height = arrange(width, layout = false)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        arrange(right - left, layout = true)
    }

    private fun arrange(width: Int, layout: Boolean): Int {
        val available = width - paddingStart - paddingEnd
        var used = 0
        var top = paddingTop
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val childWidth = child.measuredWidth
            if (used > 0 && used + childWidth > available) {
                top += rowHeight
                used = 0
                rowHeight = 0
            }
            if (layout) {
                val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingStart - used - childWidth
                    else paddingStart + used
                val childTop = if (child.id == R.id.account_name)
                    top + ((48 * resources.displayMetrics.density - child.measuredHeight) / 2).toInt().coerceAtLeast(0)
                    else top
                child.layout(left, childTop, left + childWidth, childTop + child.measuredHeight)
            }
            used += childWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight, (48 * resources.displayMetrics.density).toInt())
        }
        return top + rowHeight + paddingBottom
    }
    private companion object {
        val messageActionIds = intArrayOf(R.id.reader_header_reply, R.id.reader_header_forward)
    }

}
