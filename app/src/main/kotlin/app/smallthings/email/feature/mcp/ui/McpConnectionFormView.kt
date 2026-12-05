package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.view.View
import android.widget.EditText
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import app.smallthings.email.android.R

internal class McpConnectionFormView(
    context: Context,
    environment: McpAppearance,
    initial: McpUiForm,
    private val vm: McpUiViewModel,
) : LinearLayout(context), AutoCloseable {
    private val style = McpNativeStyle(context, environment)
    private var rendered = initial
    private var editable = false
    private var binding = false
    private var closed = false
    private val broker = style.text(initial.broker.label + "\n" + initial.broker.packageName, secondary = true)
    private val editor = EditText(context).apply { id = View.generateViewId() }
    private val name = MailFormEditor(context, context.getString(R.string.mcp_name), editor,
        R.style.TextAppearance_Email_BodySmall, R.style.TextAppearance_Email_BodyLarge)
    private val fields = MailFormGroup(context).apply { addView(name) }
    private val changed = style.text(context.getString(R.string.mcp_connection_changed), secondary = true)
    private val reload = style.button(context.getString(R.string.mcp_reload), false) { vm.reloadForm() }
    private val save = style.button(context.getString(if (initial.request) R.string.mcp_connect else R.string.mcp_save), true) {
        val value = rendered
        if (editable) vm.saveForm(value.id, value.revision, value.request)
    }
    private val revoke = style.button(context.getString(if (initial.request) R.string.mcp_deny else R.string.mcp_revoke), false) {
        val value = rendered
        if (!value.revoked) vm.revokeForm(value.id, value.revision, value.request)
    }
    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (!binding && editable && !closed) vm.editName(s?.toString().orEmpty())
        }
        override fun afterTextChanged(s: Editable?) = Unit
    }

    init {
        orientation = VERTICAL
        addView(broker, LayoutParams(-1, -2).apply { bottomMargin = style.dp(16) })
        editor.filters = arrayOf(InputFilter.LengthFilter(80))
        editor.setSingleLine(true)
        editor.imeOptions = EditorInfo.IME_ACTION_DONE
        editor.addTextChangedListener(watcher)
        addView(fields, LayoutParams(-1, -2))
        addView(changed, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        addView(reload.view, LayoutParams(-2, -2))
        addView(save.view, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        addView(revoke.view, LayoutParams(-1, -2).apply { topMargin = style.dp(4) })
    }

    fun bind(form: McpUiForm, snapshot: McpUiSnapshot, state: McpUiViewState, environment: McpAppearance) {
        if (closed || form.id != rendered.id || form.request != rendered.request) return
        rendered = form
        style.bind(environment)
        fields.bindPalette(environment.reader, environment.darkTheme)
        name.bindPalette(environment.reader, environment.colors.error)
        val reference = snapshot.connections.firstOrNull { !form.request && it.id == form.id }
            ?.let { context.connectionLabels(it, snapshot.connections).reference }
        val brokerLabel = listOfNotNull(form.broker.label, form.broker.packageName, reference).joinToString("\n")
        if (broker.getText().toString() != brokerLabel) broker.setText(brokerLabel)
        val live = if (form.request) snapshot.connectionRequests.any {
            it.id == form.id && it.revision == form.revision && it.expiresAtMillis > System.currentTimeMillis()
        } else snapshot.connections.any { it.id == form.id && it.revision == form.revision && it.revoked == form.revoked }
        val busy = form.id in state.busy
        editable = live && snapshot.available && !busy && !form.revoked
        name.setEditorEnabled(editable)
        name.setError(if (editable && form.name.isBlank()) context.getString(R.string.mcp_enter_name) else null)
        binding = true
        try {
            if (editor.text.toString() != form.name) {
                editor.setText(form.name)
                editor.setSelection(editor.text.length)
            }
        } finally { binding = false }
        changed.visibility = if (snapshot.available && !live) VISIBLE else GONE
        reload.view.visibility = changed.visibility
        style.bind(reload, !busy)
        save.view.visibility = if (form.revoked) GONE else VISIBLE
        style.bind(save, editable && form.name.isNotBlank())
        revoke.view.visibility = if (form.revoked) GONE else VISIBLE
        style.bind(revoke, live && snapshot.available && !busy && !form.revoked)
    }

    fun cancelInput() = style.cancelInput()

    override fun close() {
        if (closed) return
        closed = true
        editable = false
        editor.removeTextChangedListener(watcher)
        editor.clearFocus()
        style.close()
    }
}
