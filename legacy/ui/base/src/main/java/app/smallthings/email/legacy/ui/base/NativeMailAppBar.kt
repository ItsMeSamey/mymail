package app.smallthings.email.legacy.ui.base

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeToolbarBackground

/** Fixed toolbar host. The activity owns system-bar padding; content is laid out explicitly below it. */
class NativeMailAppBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    init { orientation = VERTICAL }
    private val initial = context.reverbUiEnvironment()
    private val backdrop = NativeToolbarBackground(
        this, initial.appearance.toolbars, initial.appearance.toolbars.backgroundColor(initial.colors),
    )

    private fun bindAppearance() {
        val ui = context.reverbUiEnvironment()
        backdrop.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }
}
