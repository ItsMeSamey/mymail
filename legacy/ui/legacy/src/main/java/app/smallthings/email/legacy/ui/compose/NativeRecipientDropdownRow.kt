package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.controls.ControlStyle

/**
 * Paint-only native decoration for the original autocomplete/alternate Android rows.
 * The empty surface is deliberately outside the View hierarchy: NativeGroupLayout consumes touch
 * events, but suggestion selection belongs to ListView and alternate actions belong to their children.
 */
class NativeRecipientDropdownRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val chrome = RecipientChromePalette(context)
    private val surface: NativeGroupLayout =
        chrome.ui.appearance.groupSurfaces.settingsChoices.create(context)
    private var contentReady = false
    private var paintedActive = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        background = null
        setWillNotDraw(false)
        contentReady = true
        bindChrome(force = true)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        bindChrome()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindChrome(force = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindChrome(force = true)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        surface.layout(0, 0, width, height)
    }

    override fun onDraw(canvas: Canvas) {
        bindChrome()
        surface.draw(canvas)
        super.onDraw(canvas)
    }

    private fun bindChrome(force: Boolean = false) {
        if (!contentReady) return
        val changed = chrome.refresh()
        val active = isSelected || isPressed
        if (!force && !changed && paintedActive == active) return
        paintedActive = active
        val colors = chrome.ui.colors
        // Android TextView ink switches immediately: change the native underlay in the same frame.
        surface.setPaletteImmediately(
            if (active) colors.surfaceContainerHighest else Color.TRANSPARENT,
            if (active) chrome.accent else Color.TRANSPARENT,
        )
        if (changed || force) {
            val controls = ControlStyle(context, colors.pageControls)
            for (index in 0 until childCount) recolor(getChildAt(index), controls)
        }
        invalidate()
    }

    private fun recolor(view: View, controls: ControlStyle) {
        val colors = chrome.ui.colors
        when (view) {
            is TextView -> {
                val secondary = view.id == R.id.text2 || view.id == R.id.alternate_header_label ||
                    view.id == R.id.alternate_address_label
                view.setTextColor(if (secondary) colors.onSurfaceVariant else colors.onSurface)
            }
            is ImageView -> when (view.id) {
                // Photos, contact badges and crypto availability/error states are not rebound here.
                R.id.alternate_remove, R.id.button_copy_email_address -> controls.applyIcon(view)
            }
            is ViewGroup -> {
                if (view.id == R.id.alternate_container_item) view.background = controls.background()
                for (index in 0 until view.childCount) recolor(view.getChildAt(index), controls)
            }
        }
    }
}
