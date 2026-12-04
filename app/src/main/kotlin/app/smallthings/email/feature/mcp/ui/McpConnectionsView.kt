package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.view.View
import android.text.format.DateUtils
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.android.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

internal class McpConnectionsView(
    context: Context,
    environment: ReverbUiEnvironment,
    private val vm: McpUiViewModel,
    private val onAvailableBroker: (McpUiAvailableBroker) -> Unit = {},
    private val onBrokerConsent: (McpUiBrokerConsent) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val style = McpNativeStyle(context, environment)
    private var snapshot = McpUiSnapshot()
    private val availableTitle = style.text(context.getString(R.string.mcp_available_apps), heading = true)
    private val availableGroup = style.group()
    private val availableRows = linkedMapOf<String, NativeSettingsRow>()
    private val savedTitle = style.text(context.getString(R.string.mcp_saved_pairings), heading = true)
    private val savedGroup = style.group()
    private val savedRows = linkedMapOf<String, NativeSettingsRow>()
    private val requestTitle = style.text(context.getString(R.string.mcp_requests), heading = true)
    private val requestGroup = style.group()
    private val recoveryTitle = style.text(context.getString(R.string.mcp_uncertain_results), heading = true)
    private val recoveryGroup = style.group()
    private val recoveryRows = linkedMapOf<String, NativeSettingsRow>()
    private val connectionGroup = style.group()
    private val connectionRows = linkedMapOf<String, NativeSettingsRow>()
    private val empty = style.row(context.getString(R.string.mcp_no_connections), context.getString(R.string.mcp_start_connection))
    private val requestRows = linkedMapOf<String, NativeSettingsRow>()
    private val brokerRows = linkedMapOf<String, McpToggle>()

    init {
        orientation = VERTICAL
        addSection(availableTitle, availableGroup)
        addSection(savedTitle, savedGroup)
        addSection(requestTitle, requestGroup)
        addSection(recoveryTitle, recoveryGroup)
        addView(connectionGroup, LayoutParams(-1, -2).apply { topMargin = style.dp(16) })
        connectionGroup.addMcpRow(empty, divider = false)
    }

    private fun addSection(title: View, group: View) {
        addView(title, LayoutParams(-1, -2).apply {
            topMargin = style.dp(24); bottomMargin = style.dp(8)
            marginStart = style.dp(4); marginEnd = style.dp(4)
        })
        addView(group, LayoutParams(-1, -2))
    }

    fun bind(next: McpUiSnapshot, state: McpUiViewState, environment: ReverbUiEnvironment) {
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
            connectionGroup.removeRow(old.view)
            style.forget(old.view)
        }
        val sessions = connected.groupBy { it.brokerGrantId }
        var index = 0
        fun place(view: View, nested: Boolean = false) {
            val params = view.layoutParams as NativeGroupLayout.LayoutParams
            params.dividerTop = index++ > 0
            params.marginStart = if (nested) style.dp(16) else 0
            connectionGroup.pointerContent.bringChildToFront(view)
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
                }.also { connectionGroup.addMcpRow(it.view) }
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
        connectionGroup.requestLayout()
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
        group: NativeGroupLayout,
        rows: MutableMap<String, NativeSettingsRow>,
        keys: List<String>,
    ) {
        ensureRows(group, rows, keys)
        keys.forEachIndexed { index, key ->
            val row = rows.getValue(key)
            (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index > 0
            group.pointerContent.bringChildToFront(row)
        }
        group.requestLayout()
    }

    private fun ensureRows(
        group: NativeGroupLayout,
        rows: MutableMap<String, NativeSettingsRow>,
        keys: List<String>,
    ) {
        val keep = keys.toSet()
        rows.keys.filter { it !in keep }.forEach { key ->
            val old = rows.remove(key)!!
            group.removeRow(old)
            style.forget(old)
        }
        keys.forEach { key ->
            rows.getOrPut(key) { style.row("").also { group.addMcpRow(it) } }
        }
    }

    fun cancelInput() = style.cancelInput()

    override fun close() {
        savedRows.values.forEach { it.bind("", onClick = null) }
        availableRows.values.forEach { it.bind("", onClick = null) }
        requestRows.values.forEach { it.bind("", onClick = null) }
        recoveryRows.values.forEach { it.bind("", onClick = null) }
        connectionRows.values.forEach { it.bind("", onClick = null) }
        style.close()
        savedRows.clear()
        availableRows.clear()
        requestRows.clear()
        recoveryRows.clear()
        connectionRows.clear()
        brokerRows.clear()
    }
}
