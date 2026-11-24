package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.controls.ControlStyle

/** Paint-only native binding for the existing full-width load-more row. */
class NativeMailFooterLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private var feedback: RippleDrawable? = null
    private var feedbackPalette: ControlPalette? = null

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
        val ui = context.reverbUiEnvironment()
        val palette = ui.colors.pageControls
        val style = ControlStyle(context, palette)
        val ink = style.foregroundStates()
        if (feedbackPalette != palette) {
            // Native ControlStyle owns state colors/alpha. Zero radius preserves the old rectangular row.
            val recipe = style.background(radius = 0)
            val existing = feedback
            if (existing == null) {
                feedback = recipe
                // The default is transparent over the host's native page; selected fill stays below the label.
                background = recipe
            } else {
                check(existing.numberOfLayers == recipe.numberOfLayers)
                existing.setColor(retainedRippleColors(palette, ink))
                for (index in 0 until recipe.numberOfLayers) {
                    existing.setDrawable(index, recipe.getDrawable(index))
                }
                // Retain the outer ripple, its hotspot and the host's active press/focus/selection.
                existing.state = drawableState
            }
            feedbackPalette = palette
        }
        // This whole-row action exclusively owns its label state and native selected/disabled contrast.
        findViewById<NativeXmlTextView>(R.id.main_text)?.setTextColor(ink)
    }
}

private const val RIPPLE_ALPHA = 40
private val selectedState = intArrayOf(android.R.attr.state_selected)
private val selectedEnabledState = intArrayOf(android.R.attr.state_selected, android.R.attr.state_enabled)

// ControlStyle.background uses this contrast recipe, but its RippleDrawable has no color getter.
private fun retainedRippleColors(palette: ControlPalette, ink: ColorStateList): ColorStateList {
    val selection = compositeOpaque(palette.selection, palette.surface, Color.alpha(palette.selection))
    val selectedInk = ink.getColorForState(selectedEnabledState, ink.defaultColor)
    val accentKeepsContrast = (1..RIPPLE_ALPHA).all { alpha ->
        ColorUtils.calculateContrast(selectedInk, compositeOpaque(palette.accent, selection, alpha)) >= 4.5
    }
    val selectedRipple = when {
        accentKeepsContrast -> palette.accent
        ColorUtils.calculateLuminance(selection) < ColorUtils.calculateLuminance(selectedInk) -> Color.BLACK
        else -> Color.WHITE
    }
    return ColorStateList(arrayOf(selectedState, intArrayOf()), intArrayOf(selectedRipple, palette.accent))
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
