package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import app.smallthings.email.android.R
import java.util.UUID
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.SettingsActionRow

internal fun McpUiCapability.labelResource(): Int = when (this) {
    McpUiCapability.READ -> R.string.mcp_read
    McpUiCapability.DRAFT_WRITE -> R.string.mcp_drafts
    McpUiCapability.MESSAGE_MODIFY -> R.string.mcp_edit
    McpUiCapability.TRASH -> R.string.mcp_trash
    McpUiCapability.PERMANENT_DELETE -> R.string.mcp_delete
    McpUiCapability.APPLICATION -> R.string.mcp_edit
    McpUiCapability.SEND -> R.string.mcp_send
}

internal fun McpUiDecision.labelResource(): Int = when (this) {
    McpUiDecision.ALLOW -> R.string.mcp_allow
    McpUiDecision.ASK -> R.string.mcp_ask
    McpUiDecision.DENY -> R.string.mcp_block
}

internal fun McpUiOperationKind.labelResource(): Int = when (this) {
    McpUiOperationKind.READ -> R.string.mcp_read
    McpUiOperationKind.EDIT_FOLDER_SETTINGS -> R.string.mcp_edit_folder_settings
    McpUiOperationKind.SYNC_ACCOUNT -> R.string.navigation_drawer_dropdown_action_sync_account
    McpUiOperationKind.CREATE_FOLDER -> R.string.mcp_create_folder
    McpUiOperationKind.CREATE_DRAFT -> R.string.mcp_create_draft
    McpUiOperationKind.UPDATE_DRAFT -> R.string.mcp_update_draft
    McpUiOperationKind.EDIT_MESSAGES -> R.string.mcp_edit
    McpUiOperationKind.MOVE -> R.string.mcp_move
    McpUiOperationKind.ARCHIVE -> R.string.mcp_archive
    McpUiOperationKind.TRASH -> R.string.mcp_trash
    McpUiOperationKind.PERMANENT_DELETE -> R.string.mcp_delete
    McpUiOperationKind.SEND -> R.string.mcp_send
}

/**
 * A single immutable plaintext body. Cursors disclose no offsets, account IDs or credentials.
 * The owning controller checks authority, generation and TTL before exposing any page.
 */
internal class McpBodyPreview(
    val id: String,
    val revision: Long,
    val fingerprint: String,
    val generation: Long,
    val createdElapsed: Long,
    val review: McpUiOperationReview,
    private val text: String?,
) {
    private val starts = ArrayList<Int>()
    private val tokens = HashMap<Int, String>()
    private val indices = HashMap<String, Int>()

    init {
        starts.add(0)
        if (text != null) {
            var offset = 0
            var pageBytes = 0
            var totalBytes = 0L
            while (offset < text.length) {
                val char = text[offset]
                val width = if (char.isHighSurrogate()) {
                    require(offset + 1 < text.length && text[offset + 1].isLowSurrogate())
                    2
                } else {
                    require(!char.isLowSurrogate())
                    1
                }
                val bytes = when {
                    width == 2 -> 4
                    char.code < 0x80 -> 1
                    char.code < 0x800 -> 2
                    else -> 3
                }
                if (pageBytes + bytes > PAGE_BYTES) {
                    starts.add(offset)
                    pageBytes = 0
                }
                pageBytes += bytes
                totalBytes += bytes
                require(totalBytes <= MAX_BODY_BYTES)
                offset += width
            }
        }
    }

    fun firstPage(): McpUiBodyPage? = if (text == null) null else page(0)

    fun page(cursor: String): McpUiBodyPage? = indices[cursor]?.let(::page)

    private fun page(index: Int): McpUiBodyPage {
        val body = checkNotNull(text)
        val end = starts.getOrNull(index + 1) ?: body.length
        return McpUiBodyPage(
            text = body.substring(starts[index], end),
            previousCursor = if (index > 0) token(index - 1) else null,
            nextCursor = if (index + 1 < starts.size) token(index + 1) else null,
        )
    }

    private fun token(index: Int): String = tokens.getOrPut(index) {
        UUID.randomUUID().toString().also { indices[it] = index }
    }

    override fun toString(): String = "McpBodyPreview(<private approval content>)"

    companion object {
        const val PAGE_BYTES = 8 * 1024
        const val MAX_BODY_BYTES = 32L * 1024 * 1024
        const val TTL_MILLIS = 2 * 60_000L
    }
}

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

internal class McpConnectionsView(
    context: Context,
    environment: McpAppearance,
    private val vm: McpUiViewModel,
    private val onAvailableBroker: (McpUiAvailableBroker) -> Unit = {},
    private val onBrokerConsent: (McpUiBrokerConsent) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val style = McpNativeStyle(context, environment)
    private var snapshot = McpUiSnapshot()
    private val availableTitle = style.text(context.getString(R.string.mcp_available_apps), heading = true)
    private val availableGroup = style.group()
    private val availableRows = linkedMapOf<String, SettingsActionRow>()
    private val savedTitle = style.text(context.getString(R.string.mcp_saved_pairings), heading = true)
    private val savedGroup = style.group()
    private val savedRows = linkedMapOf<String, SettingsActionRow>()
    private val requestTitle = style.text(context.getString(R.string.mcp_requests), heading = true)
    private val requestGroup = style.group()
    private val recoveryTitle = style.text(context.getString(R.string.mcp_uncertain_results), heading = true)
    private val recoveryGroup = style.group()
    private val recoveryRows = linkedMapOf<String, SettingsActionRow>()
    private val connectionGroup = style.group()
    private val connectionRows = linkedMapOf<String, SettingsActionRow>()
    private val empty = style.row(context.getString(R.string.mcp_no_connections), context.getString(R.string.mcp_start_connection))
    private val requestRows = linkedMapOf<String, SettingsActionRow>()
    private val brokerRows = linkedMapOf<String, McpToggle>()

    init {
        orientation = VERTICAL
        addSection(availableTitle, availableGroup)
        addSection(savedTitle, savedGroup)
        addSection(requestTitle, requestGroup)
        addSection(recoveryTitle, recoveryGroup)
        addView(connectionGroup, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        connectionGroup.addView(empty)
    }

    private fun addSection(title: View, group: View) {
        addView(title, LayoutParams(-1, -2).apply {
            topMargin = style.dp(24); bottomMargin = style.dp(8)
            marginStart = style.dp(4); marginEnd = style.dp(4)
        })
        addView(group, LayoutParams(-1, -2))
    }

    fun bind(next: McpUiSnapshot, state: McpUiViewState, environment: McpAppearance) {
        snapshot = next
        style.bind(environment)
        val now = System.currentTimeMillis()
        val choices = next.availableBrokers.filter { it.expiresAtMillis > now }
        syncRows(availableGroup, availableRows, choices.map { it.selector })
        for (choice in choices) {
            val row = availableRows.getValue(choice.selector)
            row.isEnabled = next.available && !state.loading
            row.bindMcpAction(choice.broker.label, detail = choice.broker.packageName,
                value = context.getString(R.string.mcp_review_available_app)) {
                snapshot.availableBrokers.firstOrNull {
                    it.selector == choice.selector && it.expiresAtMillis > System.currentTimeMillis()
                }?.let(onAvailableBroker)
            }
        }
        availableTitle.visibility = if (choices.isNotEmpty() && next.available) VISIBLE else GONE
        availableGroup.visibility = availableTitle.visibility
        bindSavedPairings(next, state, now)
        val brokers = next.pendingBrokers.filter { it.expiresAtMillis > now }
        val connections = next.connectionRequests.filter { it.expiresAtMillis > now }
        val operations = next.operationRequests.filter { it.expiresAtMillis > now }
        val requestIds = brokers.map { "broker:" + it.nonce } +
            connections.map { "connection:" + it.id } + operations.map { "operation:" + it.id }
        syncRows(requestGroup, requestRows, requestIds)
        brokers.forEach { request ->
            requestRows.getValue("broker:" + request.nonce).apply {
                isEnabled = next.available && request.expiresAtMillis > System.currentTimeMillis()
                bindMcpAction(request.broker.label, detail = request.broker.packageName,
                    value = context.getString(R.string.mcp_connect), onClick = {
                        snapshot.pendingBrokers.find {
                            it.nonce == request.nonce && it.expiresAtMillis > System.currentTimeMillis()
                        }?.let(onBrokerConsent)
                    })
            }
        }
        connections.forEach { request ->
            requestRows.getValue("connection:" + request.id).bindMcpAction(
                request.suggestedName,
                detail = context.getString(R.string.mcp_connect_via, request.broker.label),
                onClick = {
                    if (request.expiresAtMillis > System.currentTimeMillis()) vm.openConnectionRequest(request)
                },
            )
        }
        operations.forEach { request ->
            requestRows.getValue("operation:" + request.id).bindMcpAction(
                context.getString(request.kind.labelResource()),
                detail = request.subject?.takeIf { it.isNotBlank() } ?: request.accountName,
                value = request.connectionName,
                onClick = { if (request.expiresAtMillis > System.currentTimeMillis()) vm.review(request) },
            )
        }
        requestTitle.visibility = if (requestIds.isEmpty()) GONE else VISIBLE
        requestGroup.visibility = requestTitle.visibility

        syncRows(recoveryGroup, recoveryRows, next.recoveryRequests.map { it.id })
        next.recoveryRequests.forEach { request ->
            recoveryRows.getValue(request.id).bindMcpAction(
                context.getString(request.capability.labelResource()),
                detail = request.connectionName + "\n" + DateUtils.formatDateTime(context, request.createdAtMillis,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR),
                value = request.clientOperationId,
                onClick = { vm.openRecovery(request) },
            )
        }
        recoveryTitle.visibility = if (next.recoveryRequests.isEmpty()) GONE else VISIBLE
        recoveryGroup.visibility = recoveryTitle.visibility

        val showConnections = next.available && !state.loading
        val connected = next.connections.filterNot { it.revoked }
        ensureRows(connectionGroup, connectionRows, connected.map { it.id })
        val brokersById = next.brokers.associateBy { it.id }
        val disconnected = context.getString(R.string.mcp_disconnected)
        for (connection in connected) {
            val row = connectionRows.getValue(connection.id)
            row.isEnabled = showConnections && connection.id !in state.busy
            val labels = context.connectionLabels(connection, connected)
            val displayedParent = connection.brokerGrantId?.let(brokersById::get)
            val detail = if (displayedParent?.broker == connection.broker) labels.reference else labels.rowDetail()
            val status = disconnected.takeIf { !connection.enabled }
            row.bindMcpAction(connection.name, detail, status) {
                val current = vm.snapshots.value
                val currentState = vm.state.value
                if (current.available && !currentState.loading && connection.id !in currentState.busy) {
                    current.connections.firstOrNull { it.id == connection.id && !it.revoked }?.let(vm::openConnection)
                }
            }
            // TalkBack can focus a session without passing through its parent.
            row.contentDescription = listOfNotNull(connection.name, labels.rowDetail(), status)
                .filter(String::isNotEmpty).joinToString(", ")
        }
        connectionGroup.visibility = if (showConnections) VISIBLE else GONE
        empty.visibility = if (connected.isEmpty() && next.brokers.isEmpty()) VISIBLE else GONE

        brokerRows.keys.filter { it !in brokersById }.forEach { id ->
            val old = brokerRows.remove(id)!!
            connectionGroup.removeView(old.view)
            style.forget(old.view)
        }
        val sessions = connected.groupBy { it.brokerGrantId }
        fun place(view: View, nested: Boolean = false) {
            val params = view.layoutParams as LinearLayout.LayoutParams
            params.marginStart = if (nested) style.dp(16) else 0
            connectionGroup.bringChildToFront(view)
        }
        next.brokers.forEach { broker ->
            val row = brokerRows.getOrPut(broker.id) {
                style.toggle(broker.broker.label, broker.broker.packageName) { enabled ->
                    val current = vm.snapshots.value
                    val currentState = vm.state.value
                    if (!enabled && current.available && !currentState.loading && broker.id !in currentState.busy) {
                        val displayed = snapshot.brokers.firstOrNull { it.id == broker.id }
                        if (displayed != null && displayed in current.brokers) vm.revokeBroker(displayed)
                    }
                }.also { connectionGroup.addView(it.view) }
            }
            row.title.setPlainText(broker.broker.label)
            row.detail?.setPlainText(broker.broker.packageName)
            style.bind(row, true, showConnections && broker.id !in state.busy)
            place(row.view)
            sessions[broker.id].orEmpty().forEach { place(connectionRows.getValue(it.id), nested = true) }
        }
        for (connection in connected) {
            if (connection.brokerGrantId !in brokersById) place(connectionRows.getValue(connection.id))
        }
        updateEdges(connectionGroup)
    }

    private fun bindSavedPairings(next: McpUiSnapshot, state: McpUiViewState, now: Long) {
        val keys = buildList {
            for ((grant, choice) in next.savedPairings) {
                if (choice != null && choice.expiresAtMillis > now) add(grant.id)
                add("remove:" + grant.id)
            }
        }
        syncRows(savedGroup, savedRows, keys)
        for ((grant, choice) in next.savedPairings) {
            val review = savedRows[grant.id]
            val enabled = next.available && !state.loading && grant.id !in state.busy
            if (review != null && choice != null) {
                review.isEnabled = enabled
                review.bindMcpAction(grant.broker.label, detail = grant.broker.packageName,
                    value = context.getString(R.string.mcp_review_available_app)) {
                    snapshot.savedPairings.firstOrNull { it.grant.id == grant.id }?.available
                        ?.takeIf { it.selector == choice.selector && it.expiresAtMillis > System.currentTimeMillis() }
                        ?.let(onAvailableBroker)
                }
            }
            val remove = savedRows.getValue("remove:" + grant.id)
            val label = context.getString(R.string.mcp_remove_pairing)
            remove.isEnabled = enabled
            remove.bindMcpAction(if (review == null) grant.broker.label else label, detail = grant.broker.packageName,
                value = if (review == null) label else null) {
                snapshot.savedPairings.firstOrNull { it.grant == grant }?.let { vm.revokeBroker(it.grant) }
            }
        }
        savedTitle.visibility = if (keys.isNotEmpty() && next.available && !state.loading) VISIBLE else GONE
        savedGroup.visibility = savedTitle.visibility
    }

    private fun syncRows(
        group: MailFormGroup,
        rows: MutableMap<String, SettingsActionRow>,
        keys: List<String>,
    ) {
        ensureRows(group, rows, keys)
        keys.forEach { key ->
            val row = rows.getValue(key)
            group.bringChildToFront(row)
        }
        updateEdges(group)
    }

    private fun updateEdges(group: MailFormGroup) {
        val visible = (0 until group.childCount).map(group::getChildAt).filter { it.visibility == VISIBLE }
        visible.forEachIndexed { index, view ->
            (view as? SettingsActionRow)?.setEdges(index == 0, index == visible.lastIndex)
        }
        group.requestLayout()
    }

    private fun ensureRows(
        group: MailFormGroup,
        rows: MutableMap<String, SettingsActionRow>,
        keys: List<String>,
    ) {
        val keep = keys.toSet()
        rows.keys.filter { it !in keep }.forEach { key ->
            val old = rows.remove(key)!!
            group.removeView(old)
            style.forget(old)
        }
        keys.forEach { key ->
            rows.getOrPut(key) { style.row("").also { group.addView(it) } }
        }
    }

    fun cancelInput() = style.cancelInput()

    override fun close() {
        savedRows.values.forEach { it.bind("", null, null) }
        availableRows.values.forEach { it.bind("", null, null) }
        requestRows.values.forEach { it.bind("", null, null) }
        recoveryRows.values.forEach { it.bind("", null, null) }
        connectionRows.values.forEach { it.bind("", null, null) }
        style.close()
        savedRows.clear()
        availableRows.clear()
        requestRows.clear()
        recoveryRows.clear()
        connectionRows.clear()
        brokerRows.clear()
    }
}
