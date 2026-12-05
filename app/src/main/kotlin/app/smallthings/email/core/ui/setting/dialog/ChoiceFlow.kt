package app.smallthings.email.core.ui.setting.dialog

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.RadioButton
import kotlin.math.roundToInt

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
