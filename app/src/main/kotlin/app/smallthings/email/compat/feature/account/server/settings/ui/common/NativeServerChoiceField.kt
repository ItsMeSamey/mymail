package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerFormLayout.Choice
import org.smallthingz.ui.SettingsActionRow
import androidx.appcompat.R as AppCompatR

internal class NativeServerChoiceField<T>(
    context: Context,
    dropdowns: ReverbDropdownOwner,
    private val lifecycleOwner: LifecycleOwner,
    private val label: String,
    private val options: () -> List<T>,
    private val selected: () -> T,
    private val display: (T) -> String,
    private val onChanged: (T) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private var closed = false
    private var groupFirst = true
    private var groupLast = true
    private var requestedEnabled = true
    private var requestedVisible = true
    private val readOnly = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
    private val dropdown = dropdowns.field(context, ReverbChoiceContent(label, selected(), emptyList(), display), { rootView }) { value ->
        if (!closed && requestedEnabled && isEnabled && requestedVisible && isAttachedToWindow && isShown && hasWindowFocus() &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && value in options() && value != selected()
        ) onChanged(value)
    }

    init {
        addView(readOnly, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(dropdown.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bind()
    }

    fun bind(enabled: Boolean = true, visible: Boolean = true) {
        if (closed) return
        requestedEnabled = enabled
        requestedVisible = visible
        val choices = options().distinct()
        val value = selected()
        val mode = choiceMode(visible, enabled, choices.size, choices.singleOrNull() == value)
        val editable = mode == Choice.Editable
        isEnabled = enabled
        visibility = if (mode == Choice.Hidden) GONE else VISIBLE
        dropdown.bind(ReverbChoiceContent(label, value, if (editable) choices else emptyList(), display))
        dropdown.view.visibility = if (editable) VISIBLE else GONE
        readOnly.visibility = if (editable) GONE else VISIBLE
        readOnly.refreshMaterial()
        readOnly.isEnabled = enabled
        if (!editable) readOnly.bind(label, if (choices.isEmpty()) null else display(value), null)
    }

    fun setGroupEdges(first: Boolean, last: Boolean) {
        if (first == groupFirst && last == groupLast) return
        groupFirst = first
        groupLast = last
        readOnly.setEdges(first, last)
    }

    fun refreshAppearance() = bind(requestedEnabled, requestedVisible)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            close()
            return
        }
        bind(requestedEnabled, requestedVisible)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bind(requestedEnabled, requestedVisible)
    }

    override fun close() {
        if (closed) return
        closed = true
        dropdown.close()
    }

    private fun choiceMode(visible: Boolean, enabled: Boolean, count: Int, currentIsSole: Boolean): Choice {
        return when {
            !visible || count == 0 -> Choice.Hidden
            !enabled || (count == 1 && currentIsSole) -> Choice.ReadOnly
            else -> Choice.Editable
        }
    }
}
