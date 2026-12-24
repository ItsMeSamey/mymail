// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Kotlin now measures the joined action group.
package org.smallthingz.ui

import android.view.View
import android.view.View.MeasureSpec
import kotlin.math.roundToInt

class InspectionFooterGeometry(
    private val scene: NativeInspection,
    actions: Array<out View>,
    private val minimum: MinimumWidth,
    private val labels: Labels,
    private val wakeup: Runnable,
) {
    fun interface Labels { fun bind(action: View, text: String) }
    fun interface MinimumWidth { fun of(action: View): Int }

    private val actions = actions.copyOf().also { require(it.size in 1..2) }
    private val lastLabels = arrayOfNulls<String>(2)
    private val staging = IntArray(15)
    private val widths = IntArray(2)
    private var environment = 0L
    private var boundEnvironment = -1L
    private var measuring = false

    fun invalidateEnvironment() { environment++ }
    fun environment() = environment

    /** Publish only after the complete measurement still matches its owner and window. */
    fun measure(
        frame: NativeInspection.Frame?,
        widthSpec: Int,
        heightSpec: Int,
        rtl: Boolean,
        density: Float,
        output: IntArray,
    ): Boolean {
        require(output.size >= 11)
        if (measuring || scene.isClosed || frame == null || (actions.size == 2) != frame.selectable()) return false
        measuring = true
        val epoch = environment
        try {
            actions.forEachIndexed { index, view ->
                val text = frame.text(index + 2)
                if (epoch != boundEnvironment || text != lastLabels[index]) {
                    labels.bind(view, text)
                    lastLabels[index] = text
                }
            }
            boundEnvironment = epoch
            val width = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
                actions.sumOf {
                    it.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                    it.measuredWidth
                }
            } else MeasureSpec.getSize(widthSpec)
            arrange(width, heightSpec, rtl, density)
            if (!frame.current() || epoch != environment) {
                if (!scene.isClosed) wakeup.run()
                return false
            }
            staging.copyInto(output, endIndex = if (output.size >= 15) 15 else 11)
            return true
        } finally {
            measuring = false
        }
    }

    private fun arrange(width: Int, heightSpec: Int, rtl: Boolean, density: Float) {
        check(density.isFinite() && density > 0 && width in 0..View.MEASURED_SIZE_MASK)
        val firstMin = minimum.of(actions[0])
        val secondMin = if (actions.size == 2) minimum.of(actions[1]) else 0
        check(firstMin in 0..View.MEASURED_SIZE_MASK && secondMin in 0..View.MEASURED_SIZE_MASK)
        val clearance = if (actions.size == 2) (6 * density).roundToInt() else 0
        val heightLimit = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else (MeasureSpec.getSize(heightSpec) - clearance).coerceAtLeast(0)
        val limit = MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST)
        actions.forEachIndexed { index, view ->
            view.measure(limit, MeasureSpec.UNSPECIFIED)
            check(view.measuredWidth <= width)
            widths[index] = view.measuredWidth
        }
        val widest = maxOf(widths[0], widths[1])
        val overflow = widths.sum() > width
        // Try a tighter inline row only when the natural stack is too tall for this window.
        val tight = overflow && actions.sumOf { it.measuredHeight } > heightLimit && firstMin + secondMin <= width
        var stacked = overflow && !tight
        if (tight) {
            widths[0] = firstMin + (width - firstMin - secondMin) / 2
            widths[1] = width - widths[0]
        }
        if (!stacked) {
            measureExact()
            if (tight && actions.any { it.measuredHeight > heightLimit }) stacked = true
        }
        if (stacked) {
            widths.fill(widest)
            measureExact()
        }
        val groupWidth = if (stacked) widest else widths.sum()
        val groupLeft = if (rtl) 0 else width - groupWidth
        val height = if (stacked) actions.sumOf { it.measuredHeight } else actions.maxOf { it.measuredHeight }
        staging.fill(0)
        staging[0] = height + clearance
        staging[1] = clearance
        staging[2] = if (stacked) 1 else 0
        var offset = 0
        actions.forEachIndexed { index, action ->
            val w = widths[index]
            val h = if (stacked) action.measuredHeight else height
            val x = when {
                stacked -> groupLeft
                rtl -> groupWidth - offset - w
                else -> groupLeft + offset
            }
            val y = if (stacked) offset else 0
            rect(3 + index * 4, x, y, w, h)
            if (index == 1 && w > 0 && h > 0) {
                if (stacked) rect(11, x, y, w, 1)
                else rect(11, if (rtl) x + w - 1 else x, y, 1, h)
            }
            offset += if (stacked) h else w
        }
    }

    private fun measureExact() {
        actions.forEachIndexed { index, action ->
            action.measure(MeasureSpec.makeMeasureSpec(widths[index], MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            check(action.measuredWidth == widths[index])
        }
    }

    private fun rect(start: Int, x: Int, y: Int, width: Int, height: Int) {
        staging[start] = x
        staging[start + 1] = y
        staging[start + 2] = width
        staging[start + 3] = height
    }
}
