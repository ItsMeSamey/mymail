// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

/** Geometry in host pixels. Keep the array contract used by the pinned ChoiceWindow. */
internal object NativeChoiceWindow {
    private const val FIELD = 0
    private const val WRAPPED_MENU = 2
    private const val COMMAND = 3

    /** Marked ordinal, initial selection, then display-to-source ordinals. */
    fun orderNative(count: Int, selected: Int, footer: Boolean, currentFirst: Boolean): IntArray? {
        if (count !in 0..65535 || selected !in -1 until count) return null
        val currentOnly = count == 1 && selected == 0
        if (!footer && (count == 0 || currentOnly)) return null
        val start = if (currentFirst) selected.coerceAtLeast(0) else 0
        val marked = selected - start
        return IntArray(count + 2) { index ->
            when (index) {
                0 -> marked
                1 -> if (currentOnly) -1 else marked
                else -> (start + index - 2) % count
            }
        }
    }

    fun layoutNative(facts: IntArray, result: IntArray, measureWidth: Boolean): Boolean {
        if (facts.size != 22 || result.size != 20) return false
        val kind = facts[0]
        val anchorX = facts[1]
        val anchorY = facts[2]
        val anchorWidth = facts[3]
        val anchorHeight = facts[4]
        val hostWidth = facts[5]
        val hostHeight = facts[6]
        if (kind !in FIELD..COMMAND || minOf(anchorWidth, anchorHeight, hostWidth, hostHeight) <= 0) return false

        val left = if (kind == FIELD) 0 else facts[7].coerceIn(0, hostWidth)
        val top = facts[8].coerceIn(0, hostHeight)
        val right = if (kind == FIELD) hostWidth else facts[9].coerceIn(0, hostWidth)
        val bottom = facts[10].coerceIn(0, hostHeight)
        if (left >= right || top >= bottom) return false
        val rtl = facts[11] != 0
        val width = if (kind == FIELD) anchorWidth else maxOf(anchorWidth, facts[12]).coerceAtMost(right - left)
        result.fill(0)
        result[2] = width
        if (measureWidth) return true

        val gap = facts[13]
        val indicator = facts[14]
        val measuredRow = facts[15]
        val footer = facts[16]
        val cursor = facts[17]
        val rows = facts[18]
        if (minOf(gap, indicator, footer) < 0 || rows !in 0..65535) return false
        // A standalone command remains left-aligned even under RTL.
        val x = anchorX.toLong() + if (rtl && kind != COMMAND) anchorWidth - width else 0
        result[0] = if (kind == FIELD) anchorX else x.coerceIn(left.toLong(), (right - width).toLong()).toInt()
        if (kind == COMMAND) {
            val height = minOf(footer, bottom - top)
            result[6] = 1
            result[8] = anchorY.coerceIn(top, bottom - height)
            result[9] = height
            return true
        }

        if (cursor !in 0 until rows || footer.toLong() + gap >= bottom - top) return false
        val pickerBottom = bottom - footer - gap
        val desired = when (kind) {
            FIELD -> anchorHeight
            WRAPPED_MENU -> maxOf(anchorHeight, measuredRow)
            else -> measuredRow
        }
        val row = minOf(desired, pickerBottom - top)
        if (row <= 0) return false
        val slot = anchorY.coerceIn(top, pickerBottom - row)
        val above = (slot - top) / row
        val below = (pickerBottom - slot - row) / row
        val custom = facts[19] != -1 || facts[20] != -1
        val viewport = ChoiceViewport(rows, cursor, above, below)
        val first = if (custom) facts[19] else viewport.first
        val count = if (custom) facts[20] else viewport.visible
        if (first !in 0 until rows || count !in 1..(rows - first)) return false

        val single = kind != FIELD && count == 1
        val inset = if (single && first > 0) minOf(indicator, slot - top) else 0
        val height = count.toLong() * row + inset
        val offset = (cursor - first).toLong() * row
        val y = slot - offset - inset
        val footerY = y + height + gap
        if (height > Int.MAX_VALUE || !offset.fitsInt() || !y.fitsInt() || !footerY.fitsInt()) return false

        result[1] = y.toInt()
        result[3] = height.toInt()
        result[4] = first
        result[5] = count
        result[6] = row
        result[7] = inset
        result[8] = footerY.toInt()
        result[9] = footer
        result[10] = if (first > 0) 1 else 0
        result[11] = if (first + count < rows) 1 else 0
        result[12] = if (single) 1 else 0
        result[13] = if (cursor > 0) 1 else 0
        result[14] = if (cursor + 1 < rows) 1 else 0
        result[15] = above
        result[16] = below
        result[17] = upTable
        result[18] = if (cursor + 1 == rows && facts[21] != 0) footerTable else downTable
        result[19] = 999
        return true
    }

    private fun Long.fitsInt() = this >= Int.MIN_VALUE && this <= Int.MAX_VALUE

    fun exposed(y: Int, row: Int, top: Float, bottom: Float, closing: Boolean) =
        !closing && y >= top - .01f && y + row <= bottom + .01f

    // Each focus owner has three phases: release, repeat/modified press, first unmodified press.
    // Effects map to ChoiceWindow.key: delegate, consume, focus picker/footer, step up/down.
    private fun table(step: Int, fromFooter: Int = step, repeatFromFooter: Int = 1) =
        1 or (1 shl 3) or (step shl 6) or (1 shl 9) or (repeatFromFooter shl 12) or (fromFooter shl 15)

    private val upTable = table(step = 4, fromFooter = 2, repeatFromFooter = 2)
    private val downTable = table(step = 5)
    private val footerTable = table(step = 3)

    fun direction(table: Int, footerFocused: Boolean, down: Boolean, firstUnmodified: Boolean): Int {
        val phase = if (firstUnmodified) 2 else if (down) 1 else 0
        val slot = if (footerFocused) phase + 3 else phase
        return (table ushr (3 * slot)) and 7
    }
}
