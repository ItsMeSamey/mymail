package app.smallthings.email.legacy.ui.base

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.components.NativeUiAppearance

/** Fixed toolbar host. The activity owns system-bar padding; content is laid out explicitly below it. */
class NativeMailAppBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    init { orientation = VERTICAL }
    private val toolbarStyle = NativeUiAppearance.Default.toolbars
    private val backdrop = NativeToolbarBackground(
        this, toolbarStyle, toolbarStyle.backgroundColor(context.nativeColorScheme()),
    )

    private fun bindAppearance() {
        backdrop.bind(toolbarStyle, toolbarStyle.backgroundColor(context.nativeColorScheme()))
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
