package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import com.google.android.material.appbar.AppBarLayout
import smallthingz.ui.components.NativeToolbarBackground

/** Retains BaseActivity's AppBar/inset behavior while using the native toolbar surface. */
class NativeComposerAppBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppBarLayout(context, attrs) {
    private val initial = context.reverbUiEnvironment()
    private val backdrop = NativeToolbarBackground(
        this, initial.appearance.toolbars, initial.appearance.toolbars.backgroundColor(initial.colors),
    )

    private fun rebindEnvironment() {
        val ui = context.reverbUiEnvironment()
        backdrop.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rebindEnvironment()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindEnvironment()
    }
}
