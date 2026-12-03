package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeSettingsRow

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
    private var ui = context.reverbUiEnvironment()
    private var closed = false
    private var requestedEnabled = true
    private var requestedVisible = true
    private val readOnly = NativeSettingsRow(context, ui.colors.settingsControls)
    private val dropdown = dropdowns.field(context, DropdownContent(label, selected(), emptyList(), display), { rootView }) { value ->
        if (!closed && requestedEnabled && requestedVisible && isAttachedToWindow && isShown && hasWindowFocus() &&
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
        ui = context.reverbUiEnvironment()
        val choices = options().distinct()
        val value = selected()
        val editable = enabled && visible && choices.isNotEmpty() && (choices.size != 1 || choices.single() != value)
        isEnabled = enabled
        visibility = if (visible && choices.isNotEmpty()) VISIBLE else GONE
        dropdown.bind(DropdownContent(label, value, if (editable) choices else emptyList(), display))
        dropdown.view.visibility = if (editable) VISIBLE else GONE
        readOnly.visibility = if (editable) GONE else VISIBLE
        readOnly.applyPalette(ui.colors.settingsControls)
        readOnly.isEnabled = enabled
        if (!editable) readOnly.bind(label, detail = display(value))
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
}
