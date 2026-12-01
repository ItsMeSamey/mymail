package app.smallthings.email.core.ui.theme.api

import android.content.Context
import smallthingz.ui.components.NativeTopBarAction

/** Back navigation on a shared toolbar surface, including its mirrored glyph and touch target. */
class NativeToolbarBackAction(
    context: Context,
    ui: ReverbUiEnvironment,
    description: String = context.getString(androidx.appcompat.R.string.abc_action_bar_up_description),
) : NativeTopBarAction(
    context = context,
    density = ui.textDensity.density,
    inputRoot = { null },
    description = description,
    selectionWrapper = true,
    sharedSurface = true,
    rolePresent = true,
    initialTint = ui.appearance.toolbars.contentColor(ui.colors),
    actionStyle = ui.appearance.toolbars.action,
) {
    init {
        val tint = ui.appearance.toolbars.contentColor(ui.colors)
        setGlyph(context.nativeBackIcon().apply { setTint(tint) }, tint)
    }

    fun bind(ui: ReverbUiEnvironment, enabled: Boolean = true, onBack: () -> Unit) {
        val ink = ui.appearance.toolbars.contentColor(ui.colors)
        bindStyle(ui.appearance.toolbars.action)
        bindAction(ui.textDensity.density, enabled, ink, ink, onBack)
    }
}
