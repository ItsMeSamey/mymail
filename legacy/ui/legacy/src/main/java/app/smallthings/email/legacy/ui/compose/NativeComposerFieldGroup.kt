package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeGroupLayout

/**
 * Reverb chrome around existing composer controls.
 *
 * Inflation moves the original rows once, before presenters attach their listeners. Editor
 * instances, IDs, layout parameters, spans, IME options and autocomplete anchors stay intact.
 * Palette/configuration changes only repaint this retained tree.
 */
class NativeComposerFieldGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private var contentColumn: LinearLayout? = null
    private var nativeGroup: NativeGroupLayout? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (nativeGroup != null) return
        val originalChildren = (0 until childCount).map(::getChildAt)
        val originalLayout = originalChildren.map { it.layoutParams }
        val content = LinearLayout(context).apply {
            orientation = this@NativeComposerFieldGroup.orientation
            gravity = this@NativeComposerFieldGroup.gravity
            isBaselineAligned = this@NativeComposerFieldGroup.isBaselineAligned
        }
        // This runs before attachment: no editor/input connection or popup is retired here.
        removeAllViews()
        originalChildren.forEachIndexed { index, child ->
            content.addView(child, originalLayout[index])
        }
        val ui = context.reverbUiEnvironment()
        val group = ui.appearance.groupSurfaces.settingsGroup.create(context).apply {
            addRow(content, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        orientation = VERTICAL
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentColumn = content
        nativeGroup = group
        bindPalette()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindPalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPalette()
    }

    private fun bindPalette() {
        val group = nativeGroup ?: return
        val content = contentColumn ?: return
        val ui = context.reverbUiEnvironment()
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        // Plain retained TextViews change ink immediately, so their underlay must change atomically too.
        group.setPaletteImmediately(recipe.fillColor(ui.colors), recipe.borderColor(ui.colors))
        bindTextAndDividers(content, ui)
    }

    private fun bindTextAndDividers(view: View, ui: ReverbUiEnvironment) {
        val colors = ui.colors
        when {
            view is EditText -> view.bindNativeComposerPalette(ui)
            view is TextView -> {
                val content = view.id == R.id.identity
                view.setTextColor(if (content) colors.onSurface else colors.onSurfaceVariant)
                if (view is NativeXmlTextView) {
                    view.setExplicitHintTextColor(colors.onSurfaceVariant)
                } else {
                    view.setHintTextColor(colors.onSurfaceVariant)
                }
                // Do not replace text, token spans, cursor selection, focus or app listeners.
            }
            view.javaClass == View::class.java -> view.setBackgroundColor(colors.border)
            view is ViewGroup -> {
                for (index in 0 until view.childCount) bindTextAndDividers(view.getChildAt(index), ui)
            }
        }
    }
}
