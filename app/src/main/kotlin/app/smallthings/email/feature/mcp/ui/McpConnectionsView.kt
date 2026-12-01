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
    private val connectionTitle = style.text(context.getString(R.string.mcp_connections), heading = true)
    private val connectionGroup = style.group()
    private val connectionRows = linkedMapOf<String, NativeSettingsRow>()
    private val empty = style.row(context.getString(R.string.mcp_no_connections), context.getString(R.string.mcp_start_connection))
    private val brokerTitle = style.text(context.getString(R.string.mcp_connected_apps), heading = true)
    private val brokerGroup = style.group()
    private val requestRows = linkedMapOf<String, NativeSettingsRow>()
    private val brokerRows = linkedMapOf<String, McpToggle>()

    init {
        orientation = VERTICAL
        addSection(availableTitle, availableGroup)
        addSection(savedTitle, savedGroup)
        addSection(requestTitle, requestGroup)
        addSection(recoveryTitle, recoveryGroup)
        addSection(connectionTitle, connectionGroup)
        connectionGroup.addMcpRow(empty, divider = false)
        addSection(brokerTitle, brokerGroup)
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
        syncRows(connectionGroup, connectionRows, next.connections.map { it.id })
        val disconnected = context.getString(R.string.mcp_disconnected)
        for (connection in next.connections) {
            val row = connectionRows.getValue(connection.id)
            row.isEnabled = showConnections && connection.id !in state.busy
            row.bindMcpAction(
                title = connection.name,
                detail = context.connectionLabels(connection, next.connections).rowDetail(),
                value = disconnected.takeIf { connection.revoked || !connection.enabled },
            ) {
                val current = vm.snapshots.value
                val currentState = vm.state.value
                if (current.available && !currentState.loading && connection.id !in currentState.busy) {
                    current.connections.firstOrNull { it.id == connection.id }?.let(vm::openConnection)
                }
            }
        }
        connectionTitle.visibility = if (showConnections) VISIBLE else GONE
        connectionGroup.visibility = connectionTitle.visibility
        empty.visibility = if (next.connections.isEmpty()) VISIBLE else GONE

        val brokerIds = next.brokers.map { it.id }.toSet()
        brokerRows.keys.filter { it !in brokerIds }.forEach { id ->
            val old = brokerRows.remove(id)!!
            brokerGroup.removeRow(old.view)
            style.forget(old.view)
        }
        next.brokers.forEachIndexed { index, broker ->
            val row = brokerRows.getOrPut(broker.id) {
                style.toggle(broker.broker.label, broker.broker.packageName) { enabled ->
                    if (!enabled) snapshot.brokers.find { it.id == broker.id }?.let(vm::revokeBroker)
                }.also { brokerGroup.addMcpRow(it.view) }
            }
            row.title.setText(broker.broker.label)
            row.detail?.setText(broker.broker.packageName)
            style.bind(row, true, next.available && broker.id !in state.busy)
            (row.view.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index > 0
            brokerGroup.pointerContent.bringChildToFront(row.view)
        }
        brokerTitle.visibility = if (showConnections && next.brokers.isNotEmpty()) VISIBLE else GONE
        brokerGroup.visibility = brokerTitle.visibility
        brokerGroup.requestLayout()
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
        val keep = keys.toSet()
        rows.keys.filter { it !in keep }.forEach { key ->
            val old = rows.remove(key)!!
            group.removeRow(old)
            style.forget(old)
        }
        keys.forEachIndexed { index, key ->
            val row = rows.getOrPut(key) { style.row("").also { group.addMcpRow(it) } }
            (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index > 0
            group.pointerContent.bringChildToFront(row)
        }
        group.requestLayout()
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
