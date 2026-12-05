package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import kotlin.math.roundToInt

/** Paint-only native binding for the existing full-width load-more row. */
class NativeMailFooterLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val selectedFill = NativeWindowBackdrop.foreground(Color.TRANSPARENT, false)
    private val outline = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
    private val feedback = RippleDrawable(
        ColorStateList.valueOf(Color.TRANSPARENT),
        LayerDrawable(arrayOf(
            StateListDrawable().apply {
                addState(selectedState, selectedFill)
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            },
            outline,
        )),
        ColorDrawable(Color.WHITE),
    )

    init { background = feedback }

    override fun onFinishInflate() {
        super.onFinishInflate()
        bindNativePalette()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindNativePalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindNativePalette()
    }

    internal fun bindNativePalette() {
        val dark = context.nativeThemeIsDark()
        val colors = context.nativeSemanticPalette(dark)
        val surface = compositeOpaque(colors.pageSelection, colors.background, Color.alpha(colors.pageSelection))
        // Qualify the original two semantic foreground choices against the selected opaque fill.
        val preferred = NativeSurfaceMaterial.pageInk(surface, 0, colors.onPrimary).toInt()
        val selectedInk = if (preferred == colors.onPrimary) preferred
            else NativeSurfaceMaterial.pageInk(surface, 0, colors.onSurface).toInt()
        val ink = ColorStateList(arrayOf(disabledState, selectedState, intArrayOf()),
            intArrayOf(colors.pageDisabledContent, selectedInk, colors.onSurface))
        selectedFill.bind(colors.pageSelection, dark)
        val stroke = ColorStateList(arrayOf(disabledState, focusedState, intArrayOf()),
            intArrayOf(Color.TRANSPARENT, colors.primary, Color.TRANSPARENT))
        outline.setStroke((2 * resources.displayMetrics.density).roundToInt().coerceAtLeast(1), stroke)
        feedback.setColor(retainedRippleColors(colors, surface, selectedInk))
        findViewById<TextView>(R.id.main_text)?.setTextColor(ink)
    }
}

private const val RIPPLE_ALPHA = 40
private val selectedState = intArrayOf(android.R.attr.state_selected)
private val disabledState = intArrayOf(-android.R.attr.state_enabled)
private val focusedState = intArrayOf(android.R.attr.state_focused)

// The selected ink must stay readable throughout the platform ripple.
private fun retainedRippleColors(palette: NativeSemanticPalette, selection: Int, selectedInk: Int): ColorStateList {
    val accentKeepsContrast = (1..RIPPLE_ALPHA).all { alpha ->
        ColorUtils.calculateContrast(selectedInk, compositeOpaque(palette.primary, selection, alpha)) >= 4.5
    }
    val selectedRipple = when {
        accentKeepsContrast -> palette.primary
        ColorUtils.calculateLuminance(selection) < ColorUtils.calculateLuminance(selectedInk) -> Color.BLACK
        else -> Color.WHITE
    }
    return ColorStateList(arrayOf(selectedState, intArrayOf()), intArrayOf(selectedRipple, palette.primary))
        .withAlpha(RIPPLE_ALPHA)
}

private fun compositeOpaque(foreground: Int, background: Int, alpha: Int): Int {
    fun channel(front: Int, back: Int) = (front * alpha + back * (255 - alpha) + 127) / 255
    return Color.rgb(
        channel(Color.red(foreground), Color.red(background)),
        channel(Color.green(foreground), Color.green(background)),
        channel(Color.blue(foreground), Color.blue(background)),
    )
}
