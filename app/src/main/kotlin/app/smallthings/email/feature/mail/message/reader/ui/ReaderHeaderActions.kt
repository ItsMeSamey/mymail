package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import androidx.appcompat.widget.TooltipCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.interaction.ReaderReplyForwardMode
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole

/** Keeps the subject actions together in reading order, wrapping whole controls in narrow panes. */
class ReaderHeaderActions(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    private val alternateBindings = mutableListOf<AutoCloseable>()

    override fun onFinishInflate() {
        super.onFinishInflate()
        bindMessages(false, emptyList(), ReaderReplyForwardMode.Menu) { _, _ -> }
        bindImages(false, false) { }
    }

    internal fun bindMessages(
        active: Boolean,
        replies: List<ReplyAction>,
        mode: ReaderReplyForwardMode,
        activate: (View, Boolean) -> Unit,
    ) {
        val focusedId = findFocus()?.id
        alternateBindings.forEach { it.close() }
        alternateBindings.clear()
        for (index in childCount - 1 downTo 0) {
            val old = getChildAt(index)
            if (old is Button) retire(old)
        }
        LayoutInflater.from(context).inflate(R.layout.reader_header_message_actions, this, true)
        val ui = context.reverbUiEnvironment()
        val controls = ControlStyle(context, ui.colors.pageControls)
        val label = ui.appearance.typography[NativeTypographyRole.LABEL_LARGE]
        for (index in 0 until childCount) {
            val button = getChildAt(index) as? Button ?: continue
            val enabled = active && (button.id != R.id.reader_header_reply || replies.isNotEmpty())
            button.backgroundTintList = null
            button.background = controls.background()
            button.stateListAnimator = null
            button.setTextColor(controls.foregroundStates(normal = ui.colors.primary, selected = ui.colors.primary))
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.fontSize.value)
            button.setHorizontallyScrolling(false)
            button.enableAction(enabled) { activate(it, false) }
            if (enabled && mode == ReaderReplyForwardMode.TapPrimaryHoldAlternate) {
                val alternate = when (button.id) {
                    R.id.reader_header_reply -> R.string.reply_all_action.takeIf { replies.size > 1 && ReplyAction.REPLY_ALL in replies }
                    R.id.reader_header_forward -> R.string.forward_as_attachment_action
                    else -> null
                }
                if (alternate != null) {
                    alternateBindings += bindReaderAlternateAction(button, context.getString(alternate)) {
                        activate(button, true)
                    }
                }
            }
            if (enabled && focusedId == button.id) button.requestFocus()
        }
    }

    internal fun bindImages(show: Boolean, enabled: Boolean, activate: (View) -> Unit) {
        val old = findViewById<View>(R.id.show_pictures)
        val wasFocused = old?.hasFocus() == true
        if (old != null) retire(old)
        val button = LayoutInflater.from(context).inflate(R.layout.reader_header_images, this, false) as ImageButton
        addView(button, 1)
        val ui = context.reverbUiEnvironment()
        val controls = ControlStyle(context, ui.colors.pageControls)
        button.backgroundTintList = null
        button.background = controls.background()
        button.imageTintList = controls.foregroundStates(normal = ui.colors.primary, selected = ui.colors.primary)
        TooltipCompat.setTooltipText(button, button.contentDescription)
        button.visibility = if (show) VISIBLE else INVISIBLE
        button.enableAction(enabled, activate)
        if (enabled && wasFocused) button.requestFocus()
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
        var visibleInRow = false
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val childWidth = child.measuredWidth
            if (used > 0 && used + childWidth > available) {
                if (visibleInRow) top += rowHeight
                visibleInRow = false
                used = 0
                rowHeight = 0
            }
            if (layout) {
                val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingStart - used - childWidth
                    else paddingStart + used
                child.layout(left, top, left + childWidth, top + child.measuredHeight)
            }
            if (child.visibility == VISIBLE) visibleInRow = true
            used += childWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        return top + (if (visibleInRow) rowHeight else 0) + paddingBottom
    }
}
