package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.TooltipCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import kotlin.math.roundToInt
import org.smallthingz.ui.ToolbarIconAction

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
        val ink = context.nativeSemanticPalette().primary
        val reply = addAction(R.id.reader_header_reply, R.drawable.ic_reply, R.string.reply_action,
            active && replies.isNotEmpty(), ink, activate)
        val forward = addAction(R.id.reader_header_forward, R.drawable.ic_forward, R.string.forward_action,
            active, ink, activate)
        findViewById<View>(R.id.show_pictures)?.let(::bringChildToFront)
        when (focusedId) {
            reply.id -> if (reply.isEnabled) reply.requestFocus()
            forward.id -> if (forward.isEnabled) forward.requestFocus()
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
        val button = addAction(R.id.show_pictures, if (showing) R.drawable.ic_reader_hide_images else R.drawable.ic_image,
            if (showing) R.string.message_view_hide_remote_images_action else R.string.message_view_show_remote_images_action,
            show && enabled, context.nativeSemanticPalette().primary, activate)
        button.visibility = if (show) VISIBLE else GONE
        if (show && enabled && wasFocused) button.requestFocus()
        if (show && enabled && restoreAccessibilityFocus) {
            button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun addAction(id: Int, icon: Int, label: Int, enabled: Boolean, ink: Int, activate: (View) -> Unit): ToolbarIconAction {
        val description = context.getString(label)
        val button = ToolbarIconAction(context, null, description, AppCompatR.attr.isLightTheme).apply {
            this.id = id
            bindGlyph(context.getDrawable(icon), 24f)
            bindInk(ink)
            bindAction(enabled) { activate(this) }
            importantForAccessibility = if (enabled) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            TooltipCompat.setTooltipText(this, description)
        }
        val size = (48 * resources.displayMetrics.density).roundToInt()
        addView(button, LayoutParams(size, size))
        return button
    }

    private fun retire(button: View) {
        (button as ToolbarIconAction).cancelInput()
        button.bindAction(false) {}
        button.setOnClickListener(null)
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
        val target = (48 * resources.displayMetrics.density).roundToInt()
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
                    top + (target - child.measuredHeight).coerceAtLeast(0) / 2
                    else top
                child.layout(left, childTop, left + childWidth, childTop + child.measuredHeight)
            }
            used += childWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight, target)
        }
        return top + rowHeight + paddingBottom
    }
    private companion object {
        val messageActionIds = intArrayOf(R.id.reader_header_reply, R.id.reader_header_forward)
    }

}
