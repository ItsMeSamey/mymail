package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.widget.LinearLayout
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
                existing.setColor(style.rippleColors())
                for (index in 0 until recipe.numberOfLayers) {
                    existing.setDrawable(index, recipe.getDrawable(index))
                }
                // Retain the outer ripple, its hotspot and the host's active press/focus/selection.
                existing.state = drawableState
            }
            feedbackPalette = palette
        }
        // This whole-row action exclusively owns its label state and native selected/disabled contrast.
        findViewById<NativeXmlTextView>(R.id.main_text)?.setTextColor(style.foregroundStates())
    }
}
