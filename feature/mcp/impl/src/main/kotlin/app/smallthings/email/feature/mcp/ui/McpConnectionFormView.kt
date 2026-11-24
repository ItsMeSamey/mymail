package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.feature.mcp.impl.R
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSegmentedControl

internal class McpConnectionFormView(
    context: Context,
    environment: ReverbUiEnvironment,
    initial: McpUiForm,
    private val vm: McpUiViewModel,
) : LinearLayout(context), AutoCloseable {
    private val style = McpNativeStyle(context, environment)
    private var rendered = initial
    private var editable = false
    private var binding = false
    private var closed = false
    private val broker = style.text(initial.broker.label + "\n" + initial.broker.packageName, secondary = true)
    private val name = environment.appearance.joinedFields.createField(context, environment.colors, context.getString(R.string.mcp_name))
    private val fields = environment.appearance.joinedFields.createGroup(context, environment.colors, name)
    private val accounts = style.group()
    private val noAccounts = style.text(context.getString(R.string.mcp_no_accounts), secondary = true)
    private val accountRows = linkedMapOf<String, McpToggle>()
    private val permissions = style.group()
    private val selectors = linkedMapOf<McpUiCapability, NativeSegmentedControl>()
    private val changed = style.text(context.getString(R.string.mcp_connection_changed), secondary = true)
    private val reload = style.button(context.getString(R.string.mcp_reload), false) { vm.reloadForm() }
    private val save = style.button(context.getString(if (initial.request) R.string.mcp_connect else R.string.mcp_save), true) {
        val value = rendered
        if (editable) vm.saveForm(value.id, value.revision, value.request)
    }
    private val revoke = style.button(context.getString(if (initial.request) R.string.mcp_deny else R.string.mcp_revoke), false) {
        val value = rendered
        if (value.revoked) vm.forgetForm(value.id, value.revision)
        else vm.revokeForm(value.id, value.revision, value.request)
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
        name.editor.filters = arrayOf(InputFilter.LengthFilter(80))
        name.editor.setSingleLine(true)
        name.editor.imeOptions = EditorInfo.IME_ACTION_DONE
        name.editor.addTextChangedListener(watcher)
        addView(fields.view, LayoutParams(-1, -2))
        addSection(context.getString(R.string.mcp_accounts), accounts)
        addView(noAccounts, LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
        addSection(context.getString(R.string.mcp_permissions), permissions)
        McpUiCapability.entries.forEach { capability ->
            val selector = environment.appearance.settingsSelectors.createSegmentedControl(
                context, environment.colors.settingsControls, environment.textDensity.density,
                inputAllowed = { acceptsInput() },
            )
            selector.onSelectionRequest = { id ->
                val mode = McpUiDecision.entries.find { it.name == id }
                if (!acceptsInput() || mode == null) false
                else { vm.editPermission(capability, mode); true }
            }
            selectors[capability] = selector
            val row = style.row(context.getString(capability.labelResource()))
            val target = ReverbSegmentedTouchTarget(context, selector) { acceptsInput() }
            style.own(target)
            row.setAccessory(target)
            permissions.addMcpRow(row)
        }
        addView(changed, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        addView(reload.view, LayoutParams(-2, -2))
        addView(save.view, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        addView(revoke.view, LayoutParams(-1, -2).apply { topMargin = style.dp(4) })
    }

    private fun addSection(title: String, group: NativeGroupLayout) {
        addView(style.text(title, heading = true), LayoutParams(-1, -2).apply {
            topMargin = style.dp(24); bottomMargin = style.dp(8)
            marginStart = style.dp(4); marginEnd = style.dp(4)
        })
        addView(group, LayoutParams(-1, -2))
    }

    fun bind(form: McpUiForm, snapshot: McpUiSnapshot, state: McpUiViewState, environment: ReverbUiEnvironment) {
        if (closed || form.id != rendered.id || form.request != rendered.request) return
        rendered = form
        style.bind(environment)
        fields.bindPalette(environment.colors)
        val live = if (form.request) snapshot.connectionRequests.any {
            it.id == form.id && it.revision == form.revision && it.expiresAtMillis > System.currentTimeMillis()
        } else snapshot.connections.any { it.id == form.id && it.revision == form.revision && it.revoked == form.revoked }
        val busy = form.id in state.busy
        editable = live && snapshot.available && !busy && !form.revoked
        name.setEditorEnabled(editable)
        name.setError(if (editable && form.name.isBlank()) context.getString(R.string.mcp_enter_name) else null)
        binding = true
        try {
            if (name.editor.text.toString() != form.name) {
                name.editor.setText(form.name)
                name.editor.setSelection(name.editor.text.length)
            }
        } finally { binding = false }
        val choices = snapshot.accounts.associateBy { it.id }.toMutableMap()
        form.policy.accountIds.forEach { id ->
            if (id !in choices) choices[id] = McpUiAccount(id, context.getString(R.string.mcp_unavailable_account), null)
        }
        accountRows.keys.filterNot { it in choices }.toList().forEach { id ->
            val old = accountRows.remove(id)!!
            accounts.removeRow(old.view)
            style.forget(old.view)
        }
        choices.values.forEachIndexed { index, account ->
            val toggle = accountRows.getOrPut(account.id) {
                style.toggle(account.title, account.detail) { selected ->
                    if (editable) vm.editAccount(account.id, selected)
                }.also { accounts.addMcpRow(it.view) }
            }
            toggle.title.setText(account.title)
            toggle.detail?.setText(account.detail.orEmpty())
            style.bind(toggle, account.id in form.policy.accountIds, editable)
            accounts.pointerContent.bringChildToFront(toggle.view)
            (toggle.view.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index > 0
        }
        accounts.requestLayout()
        noAccounts.setText(context.getString(if (choices.isEmpty()) R.string.mcp_no_accounts else R.string.mcp_select_account))
        noAccounts.visibility = if (snapshot.available && form.policy.accountIds.isEmpty()) VISIBLE else GONE
        selectors.forEach { (capability, selector) ->
            selector.isEnabled = editable
            selector.bind(
                McpUiDecision.entries.map { NativeChoice(it.name, context.getString(it.labelResource()), contentDescription =
                    context.getString(capability.labelResource()) + ": " + context.getString(it.labelResource())) },
                form.policy.permissions[capability]?.name ?: McpUiDecision.DENY.name,
                environment.colors.settingsControls, environment.textDensity.density,
            )
        }
        changed.visibility = if (snapshot.available && !live) VISIBLE else GONE
        reload.view.visibility = changed.visibility
        style.bind(reload, !busy)
        val knownAccountIds = snapshot.accounts.map { it.id }.toSet()
        save.view.visibility = if (form.revoked) GONE else VISIBLE
        style.bind(save, editable && form.name.isNotBlank() && form.policy.accountIds.isNotEmpty() &&
            form.policy.accountIds.all { it in knownAccountIds })
        style.bind(revoke, live && snapshot.available && !busy, context.getString(when {
            form.revoked -> R.string.mcp_forget
            form.request -> R.string.mcp_deny
            else -> R.string.mcp_revoke
        }))
    }

    fun cancelInput() = style.cancelInput()

    private fun acceptsInput(): Boolean = editable && !closed && isAttachedToWindow && isShown && hasWindowFocus() &&
        findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    override fun close() {
        if (closed) return
        closed = true
        editable = false
        name.editor.removeTextChangedListener(watcher)
        name.editor.clearFocus()
        selectors.values.forEach { it.onSelectionRequest = null }
        style.close()
    }
}
