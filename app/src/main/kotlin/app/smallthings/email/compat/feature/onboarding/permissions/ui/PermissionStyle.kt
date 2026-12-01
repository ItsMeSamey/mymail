package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlin.math.roundToInt

/** One appearance per retained page; colors can be rebound without replacing controls. */
internal class PermissionStyle(private val context: Context) : AutoCloseable {
    var environment = context.reverbUiEnvironment()
        private set
    val appearance get() = environment.appearance
    val colors get() = environment.colors
    private val labels = mutableListOf<NativeText>()
    private val buttons = mutableListOf<Pair<NativeMaterialButtonView, String>>()
    private var closed = false

    fun dp(value: Number) = (value.toFloat() * context.resources.displayMetrics.density).roundToInt()

    fun heading(value: String) = NativeText(context, colors.pageControls, appearance.statusContent.text).apply {
        text = value
        isAccessibilityHeading = true
        labels += this
    }

    fun button(label: String, filled: Boolean, action: () -> Unit) = NativeMaterialButtonView(
        context = context,
        recipe = if (filled) appearance.buttons.footerContinue else appearance.buttons.footerBack,
        density = environment.textDensity,
        resolver = environment.fontResolver,
        onClick = action,
    ).apply {
        bind(label, true, colors.buttonPalette)
        buttons += this to label
    }

    fun refresh() {
        if (closed) return
        environment = context.reverbUiEnvironment()
        labels.forEach { it.applyPalette(colors.pageControls) }
        buttons.forEach { (button, label) ->
            button.bindTypography(environment.textDensity, environment.fontResolver)
            button.bind(label, true, colors.buttonPalette)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        buttons.forEach { (button, _) -> button.close() }
    }
}
