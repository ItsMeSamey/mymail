package app.smallthings.email.legacy.ui.messageview

import kotlin.math.ceil
import kotlin.math.roundToLong

internal object ReaderHeaderLayout {
    data class NameSlot(val width: Int, val gap: Int)
    data class Positions(val nameLeft: Int, val countLeft: Int)

    fun nameSlot(width: Int, countWidth: Int, spacing: Int): NameSlot {
        val remaining = (width - countWidth).coerceAtLeast(0)
        // Reserve the badge and one pixel of name before spending space on a gap.
        val gap = if (countWidth > 0) minOf(spacing, (remaining - 1).coerceAtLeast(0)) else 0
        return NameSlot(remaining - gap, gap)
    }

    fun positions(width: Int, nameWidth: Int, countWidth: Int, gap: Int, rtl: Boolean): Positions {
        val countStart = if (nameWidth > 0) nameWidth + gap else 0
        return if (rtl) Positions(width - nameWidth, width - countStart - countWidth) else Positions(0, countStart)
    }

    fun inlineDate(width: Int, dateWidth: Int, cryptoWidth: Int, textSize: Float, density: Float): Boolean {
        if (dateWidth < 0) return false
        fun dp(value: Int) = (value * density).roundToLong()
        val crypto = if (cryptoWidth < 0) 0L else cryptoWidth + dp(4)
        // A fixed eight-em reserve keeps the date stable as contacts resolve.
        val reserve = maxOf(dp(160), dp(40) + crypto + ceil(textSize * 8).toLong())
        return width.toLong() >= dateWidth + reserve
    }
}
