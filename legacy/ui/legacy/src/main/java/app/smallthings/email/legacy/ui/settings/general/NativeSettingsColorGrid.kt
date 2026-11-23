package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import kotlin.math.ceil
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeChoiceStyle
import smallthingz.ui.components.NativeTextRole

/** Actual native radio chips; this owner only arranges their intrinsic touch targets. */
internal class NativeSettingsColorGrid(
    context: Context,
    private val preference: ReverbColorPreference,
    private val onSelected: (Int) -> Boolean,
) : ViewGroup(context), AutoCloseable {
    private val values = preference.colors.toList().let {
        if (preference.color in it) it else listOf(preference.color) + it
    }
    private val chips = values.map { color ->
        val ui = context.reverbUiEnvironment()
        NativeChip(
            context, ui.colors.settingsControls,
            NativeChoiceStyle(iconSizeDp = 24f, iconGapDp = 0f,
                normalIconRole = NativeTextRole.CONTENT, selectedIconRole = NativeTextRole.CONTENT),
            NativeChoiceSemantics.RADIO,
        ).apply {
            filterTouchesWhenObscured = true
            // NativeChip applies palette.content as its tint; keep the mask opaque so alpha is applied once.
            setIcons(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(android.graphics.Color.WHITE) })
            val originalIndex = preference.colors.indexOf(color)
            contentDescription = if (originalIndex >= 0) preference.colorLabels[originalIndex]
                else context.getString(R.string.settings_color_current)
            onActivationRequest = { if (!closed && preference.isEnabled) onSelected(color) else false }
        }
    }
    private var columns = 1
    private var rowHeight = 0
    private var closed = false

    init {
        filterTouchesWhenObscured = true
        chips.forEach { addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }
        bindAppearance()
    }

    fun bindAppearance() {
        if (closed) return
        val ui = context.reverbUiEnvironment()
        chips.forEachIndexed { index, chip ->
            chip.applyPalette(ui.colors.settingsControls.copy(content = values[index]))
            chip.bind("", preference.color == values[index])
            chip.isEnabled = preference.isEnabled
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minimum = ceil(48f * resources.displayMetrics.density).toInt()
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        chips.forEach { it.measure(unspecified, unspecified) }
        val desiredCell = maxOf(minimum, chips.maxOfOrNull { it.measuredWidth } ?: minimum)
        val width = resolveSize(desiredCell * minOf(5, chips.size), widthMeasureSpec)
        columns = (width / desiredCell).coerceAtLeast(1)
        val cellWidth = width / columns
        chips.forEach { it.measure(MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY), unspecified) }
        rowHeight = maxOf(minimum, chips.maxOfOrNull { it.measuredHeight } ?: minimum)
        val rows = (chips.size + columns - 1) / columns
        setMeasuredDimension(width, resolveSize(rows * rowHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val cellWidth = width / columns
        chips.forEachIndexed { index, child ->
            val column = index % columns
            val visualColumn = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) columns - 1 - column else column
            val x = visualColumn * cellWidth
            val y = index / columns * rowHeight
            child.layout(x, y, x + cellWidth, y + rowHeight)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        chips.forEach { it.close() }
    }
}
