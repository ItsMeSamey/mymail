package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.view.View
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.common.DropdownGroup

internal data class ReverbChoiceContent<T>(
    val caption: String,
    val selected: T,
    val options: List<T>,
    val optionLabel: (T) -> String,
)

internal class ReverbChoiceField<T>(
    context: Context,
    group: DropdownGroup,
    content: ReverbChoiceContent<T>,
    private val inputRoot: (() -> View?)?,
    private val priorFocus: () -> View?,
    onSelected: (T) -> Unit,
    private val release: (ReverbChoiceField<T>) -> Unit,
) : AutoCloseable {
    private var model = content.copy(options = content.options.toList())
    private var closed = false
    private var inputSuspended = false
    var enabled = true
        set(value) {
            if (field == value) return
            field = value
            refreshAppearance()
        }

    private val dropdown: DropdownField<T> = group.field(context, model.asDropdown(), inputRoot) { value ->
        val target = inputRoot?.invoke()
        if (!closed && enabled && !inputSuspended && value != model.selected && value in model.options &&
            (target == null || target.isAttachedToWindow && target.isShown && target.hasWindowFocus())
        ) onSelected(value)
    }

    val view: View get() = dropdown.view
    val trigger: View get() = view
    val beforeOpenFocus: View? get() = priorFocus()

    fun suspendInput() {
        inputSuspended = true
        trigger.cancelPendingInputEvents()
        trigger.isClickable = false
    }

    fun bind(content: ReverbChoiceContent<T>) {
        if (closed) return
        model = content.copy(options = content.options.toList())
        refreshAppearance()
    }

    private fun ReverbChoiceContent<T>.asDropdown() =
        DropdownContent(caption, selected, if (enabled) options else emptyList(), optionLabel)

    fun refreshAppearance() {
        if (closed) return
        // Removing choices retires an open session while keeping the disabled value readable.
        dropdown.bind(model.asDropdown())
        if (!enabled && model.options.any { it != model.selected }) view.visibility = View.VISIBLE
    }

    override fun close() {
        if (closed) return
        closed = true
        dropdown.close()
        release(this)
    }
}
