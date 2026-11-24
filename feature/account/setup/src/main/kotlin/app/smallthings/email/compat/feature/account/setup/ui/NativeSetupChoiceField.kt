package app.smallthings.email.compat.feature.account.setup.ui

import android.content.Context
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeSettingsRow

internal class NativeSetupChoiceField<T>(
    context: Context,
    dropdowns: ReverbDropdownOwner,
    private val label: String,
    private val options: () -> List<T>,
    private val selected: () -> T,
    private val display: (T) -> String,
    onChanged: (T) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private var closed = false
    private val row = NativeSettingsRow(context, context.reverbUiEnvironment().colors.settingsControls)
    private val field = dropdowns.field(context, DropdownContent(label, selected(), emptyList(), display), { rootView }) { value ->
        if (!closed && isEnabled && isShown && value in options() && value != selected()) onChanged(value)
    }

    init {
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(field.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bind()
    }

    fun bind(enabled: Boolean = true, visible: Boolean = true) {
        if (closed) return
        val choices = options().distinct()
        val value = selected()
        isEnabled = enabled
        visibility = if (visible && choices.isNotEmpty()) VISIBLE else GONE
        val editable = enabled && visible && choices.any { it != value }
        field.bind(DropdownContent(label, value, if (editable) choices else emptyList(), display))
        row.visibility = if (editable) GONE else VISIBLE
        if (!editable) {
            row.applyPalette(context.reverbUiEnvironment().colors.settingsControls)
            row.isEnabled = enabled
            row.bind(title = label, value = if (choices.isEmpty()) null else display(value))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        field.close()
    }
}
