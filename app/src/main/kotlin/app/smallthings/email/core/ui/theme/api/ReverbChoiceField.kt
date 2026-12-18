package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.view.View
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.NativeChoiceField
import org.smallthingz.ui.NativeMailChoice

internal data class ReverbChoiceContent<T>(
    val caption: String,
    val selected: T,
    val options: List<T>,
    val optionLabel: (T) -> String,
)

internal class ReverbChoiceField<T>(
    context: Context,
    content: ReverbChoiceContent<T>,
    allowsInput: () -> Boolean,
    beforeOpen: () -> Unit,
    private val onSelected: (T) -> Unit,
    private val release: (ReverbChoiceField<T>) -> Unit,
) : AutoCloseable {
    private var priorFocus: java.lang.ref.WeakReference<View>? = null
    val beforeOpenFocus: View? get() = priorFocus?.get()
    val view: NativeChoiceField = NativeChoiceField(context, { count, selected ->
        priorFocus = trigger.rootView.findFocus()?.let { java.lang.ref.WeakReference(it) }
        beforeOpen()
        NativeMailChoice.open(count, selected)
    }, AppCompatR.attr.isLightTheme)
    private var closed = false
    val trigger: View get() = view.inputTarget
    private var inputSuspended = false
    private var model = content
    var enabled = true
        set(value) {
            if (field == value && (value || !trigger.isEnabled)) return
            field = value
            bind(model)
        }

    fun suspendInput() {
        inputSuspended = true
        trigger.cancelPendingInputEvents()
        trigger.isClickable = false
    }

    private var values = emptyList<T>()
    private var selected = content.selected
    private var snapshot = Any()

    init {
        view.useParentSpacing()
        view.ownerAllowsInput = { enabled && !closed && !inputSuspended && allowsInput() }
        bind(content)
    }

    fun bind(content: ReverbChoiceContent<T>) {
        if (closed) return
        model = content.copy(options = content.options.toList())
        val options = model.options
        if (options != values || selected != content.selected) snapshot = Any()
        selected = content.selected
        values = options
        val editable = options.any { it != selected }
        val identity = snapshot
        view.bind(identity, content.caption, content.optionLabel(selected), options.map(content.optionLabel),
            options.indexOf(selected), editable && enabled) { index ->
            if (!closed && identity === snapshot && index in values.indices && values[index] != selected) {
                onSelected(values[index])
            }
        }
        view.visibility = if (editable) View.VISIBLE else View.GONE
    }

    override fun close() {
        if (closed) return
        // Closing the popup may restore focus to this trigger before a compact row replaces it.
        inputSuspended = false
        view.close()
        priorFocus = null
        closed = true
        view.ownerAllowsInput = { false }
        view.bind(Unit, "", "", emptyList(), -1, false) {}
        trigger.setOnClickListener(null)
        trigger.isClickable = false
        trigger.isFocusable = false
        release(this)
    }
}
