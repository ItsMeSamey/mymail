package app.smallthings.email.compat.feature.account.setup.ui

import android.content.Context
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import org.smallthingz.ui.SettingsActionRow
import androidx.appcompat.R as AppCompatR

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
    private val row = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
    private val field = dropdowns.field(context, ReverbChoiceContent(label, selected(), emptyList(), display), { rootView }) { value ->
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
        field.bind(ReverbChoiceContent(label, value, if (editable) choices else emptyList(), display))
        row.visibility = if (editable) GONE else VISIBLE
        if (!editable) {
            row.refreshMaterial()
            row.isEnabled = enabled
            row.bind(label, if (choices.isEmpty()) null else display(value), null)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        field.close()
    }
}
