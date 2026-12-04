package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import org.smallthingz.ui.MaterialActionButton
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
    private val buttons = mutableListOf<Pair<MaterialActionButton, String>>()
    private var closed = false

    fun dp(value: Number) = (value.toFloat() * context.resources.displayMetrics.density).roundToInt()

    fun heading(value: String) = NativeText(context, colors.pageControls, appearance.statusContent.text).apply {
        text = value
        isAccessibilityHeading = true
        labels += this
    }

    fun button(label: String, filled: Boolean, action: () -> Unit) = MaterialActionButton(
        context = context,
        role = if (filled) MaterialActionButton.Role.FOOTER_CONTINUE else MaterialActionButton.Role.FOOTER_BACK,
        onActivate = action,
    ).apply {
        bind(label, true, environment.darkTheme)
        buttons += this to label
    }

    fun refresh() {
        if (closed) return
        environment = context.reverbUiEnvironment()
        labels.forEach { it.applyPalette(colors.pageControls) }
        buttons.forEach { (button, label) ->

            button.bind(label, true, environment.darkTheme)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        buttons.forEach { (button, _) -> button.close() }
    }
}
