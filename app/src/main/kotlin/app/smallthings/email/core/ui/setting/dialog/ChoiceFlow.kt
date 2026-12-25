package app.smallthings.email.core.ui.setting.dialog

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import kotlin.math.roundToInt
import org.smallthingz.ui.MaterialActionButton

internal val settingRadioSemantics = object : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = RadioButton::class.java.name
        info.isCheckable = true
        info.isChecked = host.isSelected
    }
}

internal class ChoiceFlow(context: Context, private val cellDp: Int, private val gapDp: Int, private val maxColumns: Int = Int.MAX_VALUE) : ViewGroup(context) {
    private val cell get() = (cellDp * resources.displayMetrics.density).roundToInt()
    private val gap get() = (gapDp * resources.displayMetrics.density).roundToInt()
    private var columns = 1
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns = ((width + gap) / (cell + gap)).coerceIn(1, maxColumns)
        for (index in 0 until childCount) getChildAt(index).measure(
            MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
        )
        val rows = (childCount + columns - 1) / columns
        val height = if (rows == 0) 0 else rows * cell + (rows - 1) * gap
        val gridWidth = minOf(columns, childCount) * (cell + gap) - gap
        setMeasuredDimension(resolveSize(gridWidth.coerceAtLeast(0), widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (index in 0 until childCount) {
            val logical = (index % columns) * (cell + gap)
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - logical - cell else logical
            val y = (index / columns) * (cell + gap)
            getChildAt(index).layout(x, y, x + cell, y + cell)
        }
    }
}

internal class SettingsSegments @JvmOverloads constructor(
    context: Context,
    private val icon: (String) -> Drawable? = { null },
) : LinearLayout(context), AutoCloseable {
    private val buttons = linkedMapOf<String, MaterialActionButton>()
    private var closed = false

    fun bind(options: List<Pair<String, String>>, selected: String, enabled: Boolean, onSelect: (String) -> Unit) {
        if (closed) return
        val ids = options.map { it.first }
        buttons.keys.filter { it !in ids }.forEach { key ->
            buttons.remove(key)?.let { it.close(); removeView(it) }
        }
        val dark = context.nativeThemeIsDark()
        options.forEachIndexed { index, (id, title) ->
            val active = id == selected
            val role = if (active) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.TONAL
            var button = buttons[id]
            if (button == null || button.role != role) {
                val focused = button?.hasFocus() == true
                val accessibilityFocused = button?.isAccessibilityFocused == true
                button?.let { it.close(); removeView(it) }
                button = MaterialActionButton(context, role) {}
                button.setCompactHorizontalPadding(true)
                icon(id)?.let(button::setLeadingIcon)
                button.accessibilityDelegate = settingRadioSemantics
                buttons[id] = button
                addView(button, index, LayoutParams(0, -2, 1f))
                if (focused) button.requestFocus()
                if (accessibilityFocused) button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
            button.isSelected = active
            button.bind(title, enabled, dark) { if (!closed) onSelect(id) }
        }
        if (ids.indices.any { getChildAt(it) !== buttons[ids[it]] }) {
            ids.forEach { bringChildToFront(buttons.getValue(it)) }
        }
    }

    fun cancelInput() = buttons.values.forEach { it.cancelInput() }

    fun preferredWidth(): Int {
        val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        return buttons.values.maxOfOrNull { button ->
            button.measure(natural, natural)
            button.measuredWidth
        }?.times(buttons.size) ?: 0
    }

    override fun close() {
        closed = true
        buttons.values.forEach { it.close() }
    }
}
