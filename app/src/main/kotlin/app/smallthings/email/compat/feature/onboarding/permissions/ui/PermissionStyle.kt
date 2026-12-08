package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import org.smallthingz.ui.MaterialActionButton
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.compat.feature.account.common.ui.bindAccountStatusTypography
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

/** One appearance per retained page; colors can be rebound without replacing controls. */
internal class PermissionStyle(private val context: Context) : AutoCloseable {
    val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    val palette get() = NativeReaderPalette.resolve(context, dark)
    val colors get() = NativeSemanticPalette.resolve(context, dark)
    private val labels = mutableListOf<NativeRichTextView>()
    private val buttons = mutableListOf<Pair<MaterialActionButton, String>>()
    private var closed = false

    fun dp(value: Number) = (value.toFloat() * context.resources.displayMetrics.density).roundToInt()

    fun heading(value: String) = NativeRichTextView(context).apply {
        text = value
        isAccessibilityHeading = true
        labels += this
    }

    fun button(label: String, filled: Boolean, action: () -> Unit) = MaterialActionButton(
        context = context,
        role = if (filled) MaterialActionButton.Role.FOOTER_CONTINUE else MaterialActionButton.Role.FOOTER_BACK,
        onActivate = action,
    ).apply {
        bind(label, true, dark)
        buttons += this to label
    }

    fun refresh() {
        if (closed) return
        labels.forEach { label ->
            label.bindAccountStatusTypography()
            label.setTextColor(colors.onSurface)
        }
        buttons.forEach { (button, label) ->
            button.bind(label, true, dark)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        buttons.forEach { (button, _) -> button.close() }
    }
}
