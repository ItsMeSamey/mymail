package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R

/**
 * Retained composer ScrollView: only app-owned underlay and plain-editor paint are rebound.
 * Child instances, layout parameters, scrolling, HTML previews and draft/editor engines stay put.
 */
class NativeComposerContentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle,
) : ScrollView(context, attrs, defStyleAttr) {
    override fun onFinishInflate() {
        super.onFinishInflate()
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
        val ui = context.reverbUiEnvironment()
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        // Subject and recipients are already owned by NativeComposerFieldGroup.
        intArrayOf(R.id.message_content, R.id.upper_signature, R.id.quoted_text, R.id.lower_signature)
            .forEach { id -> findViewById<EditText>(id)?.bindNativeComposerPalette(ui) }
        // The sole direct plain View is the source layout's divider, not message/authored content.
        val column = getChildAt(0) as? ViewGroup ?: return
        for (index in 0 until column.childCount) {
            val child = column.getChildAt(index)
            if (child.javaClass == View::class.java) child.setBackgroundColor(ui.colors.border)
        }
    }
}
