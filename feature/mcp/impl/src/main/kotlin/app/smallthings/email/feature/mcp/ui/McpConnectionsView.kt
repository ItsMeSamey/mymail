package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.view.View
import android.text.format.DateUtils
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.feature.mcp.impl.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

internal class McpConnectionsView(
    context: Context,
    environment: ReverbUiEnvironment,
    private val vm: McpUiViewModel,
    private val onBrokerConsent: (McpUiBrokerConsent) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val style = McpNativeStyle(context, environment)
    private var snapshot = McpUiSnapshot()
    private val allow = style.toggle(context.getString(R.string.mcp_allow_connections), null) { enabled ->
        vm.setEnabled(enabled, snapshot.revision)
    }
    private val allowGroup = style.group()
    private val requestTitle = style.text(context.getString(R.string.mcp_requests), heading = true)
    private val requestGroup = style.group()
    private val recoveryTitle = style.text(context.getString(R.string.mcp_uncertain_results), heading = true)
    private val recoveryGroup = style.group()
    private val recoveryRows = linkedMapOf<String, NativeSettingsRow>()
    private val connectionTitle = style.text(context.getString(R.string.mcp_connections), heading = true)
    private val connectionGroup = style.group()
    private val empty = style.text(context.getString(R.string.mcp_no_connections), secondary = true)
    private val brokerTitle = style.text(context.getString(R.string.mcp_connected_apps), heading = true)
    private val brokerGroup = style.group()
    private val requestRows = linkedMapOf<String, NativeSettingsRow>()
    private val connectionRows = linkedMapOf<String, NativeSettingsRow>()
    private val brokerRows = linkedMapOf<String, McpToggle>()

    init {
        orientation = VERTICAL
        allowGroup.addMcpRow(allow.view)
        addView(allowGroup)
        addSection(requestTitle, requestGroup)
        addSection(recoveryTitle, recoveryGroup)
        addSection(connectionTitle, connectionGroup)
        addView(empty, LayoutParams(-1, -2).apply { topMargin = style.dp(12) })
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
        style.bind(allow, next.enabled, next.available && McpUiViewModel.GLOBAL !in state.busy)
        val requestIds = next.pendingBrokers.map { "broker:" + it.nonce } +
            next.connectionRequests.map { "connection:" + it.id } +
            next.operationRequests.map { "operation:" + it.id }
        syncRows(requestGroup, requestRows, requestIds) { key ->
            if (key.startsWith("broker:")) {
                val nonce = key.removePrefix("broker:")
                snapshot.pendingBrokers.find { it.nonce == nonce && it.expiresAtMillis > System.currentTimeMillis() }
                    ?.let(onBrokerConsent)
            } else if (key.startsWith("connection:")) {
                val id = key.removePrefix("connection:")
                snapshot.connectionRequests.find { it.id == id }?.let(vm::openConnectionRequest)
            } else {
                val id = key.removePrefix("operation:")
                snapshot.operationRequests.find { it.id == id }?.let(vm::review)
            }
        }
        next.pendingBrokers.forEach { request ->
            requestRows.getValue("broker:" + request.nonce).apply {
                isEnabled = next.available && request.expiresAtMillis > System.currentTimeMillis()
                bind(request.broker.label, detail = request.broker.packageName,
                    value = context.getString(R.string.mcp_connect), onClick = {
                        snapshot.pendingBrokers.find {
                            it.nonce == request.nonce && it.expiresAtMillis > System.currentTimeMillis()
                        }?.let(onBrokerConsent)
                    })
            }
        }
        next.connectionRequests.forEach { request ->
            requestRows.getValue("connection:" + request.id).bind(
                request.suggestedName,
                detail = context.getString(R.string.mcp_connect_via, request.broker.label),
                onClick = {
                    snapshot.connectionRequests.find { it.id == request.id }?.let(vm::openConnectionRequest)
                },
            )
        }
        next.operationRequests.forEach { request ->
            requestRows.getValue("operation:" + request.id).bind(
                context.getString(request.kind.labelResource()),
                detail = request.subject?.takeIf { it.isNotBlank() } ?: request.accountName,
                value = request.connectionName,
                onClick = { snapshot.operationRequests.find { it.id == request.id }?.let(vm::review) },
            )
        }
        requestTitle.visibility = if (requestIds.isEmpty()) GONE else VISIBLE
        requestGroup.visibility = requestTitle.visibility

        syncRows(recoveryGroup, recoveryRows, next.recoveryRequests.map { it.id }) { id ->
            snapshot.recoveryRequests.find { it.id == id }?.let(vm::openRecovery)
        }
        next.recoveryRequests.forEach { request ->
            recoveryRows.getValue(request.id).bind(
                context.getString(request.capability.labelResource()),
                detail = request.connectionName + "\n" + DateUtils.formatDateTime(context, request.createdAtMillis,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR),
                value = request.clientOperationId,
                onClick = { snapshot.recoveryRequests.find { it.id == request.id }?.let(vm::openRecovery) },
            )
        }
        recoveryTitle.visibility = if (next.recoveryRequests.isEmpty()) GONE else VISIBLE
        recoveryGroup.visibility = recoveryTitle.visibility

        syncRows(connectionGroup, connectionRows, next.connections.map { it.id }) { id ->
            snapshot.connections.find { it.id == id }?.let(vm::openConnection)
        }
        next.connections.forEach { connection ->
            connectionRows.getValue(connection.id).bind(
                connection.name,
                detail = connection.broker.label,
                value = when {
                    connection.revoked -> context.getString(R.string.mcp_revoked)
                    connection.enabled -> null
                    else -> context.getString(R.string.mcp_disconnected)
                },
                onClick = { snapshot.connections.find { it.id == connection.id }?.let(vm::openConnection) },
            )
        }
        connectionGroup.visibility = if (next.connections.isEmpty()) GONE else VISIBLE
        empty.visibility = if (next.connections.isEmpty() && !state.loading) VISIBLE else GONE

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
        brokerTitle.visibility = if (next.brokers.isEmpty()) GONE else VISIBLE
        brokerGroup.visibility = brokerTitle.visibility
        brokerGroup.requestLayout()
    }

    private fun syncRows(
        group: NativeGroupLayout,
        rows: MutableMap<String, NativeSettingsRow>,
        keys: List<String>,
        onClick: (String) -> Unit,
    ) {
        val keep = keys.toSet()
        rows.keys.filter { it !in keep }.forEach { key ->
            val old = rows.remove(key)!!
            group.removeRow(old)
            style.forget(old)
        }
        keys.forEachIndexed { index, key ->
            val row = rows.getOrPut(key) { style.row("", onClick = { onClick(key) }).also { group.addMcpRow(it) } }
            (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index > 0
            group.pointerContent.bringChildToFront(row)
        }
        group.requestLayout()
    }

    fun cancelInput() = style.cancelInput()

    override fun close() {
        requestRows.values.forEach { it.bind("", onClick = null) }
        recoveryRows.values.forEach { it.bind("", onClick = null) }
        connectionRows.values.forEach { it.bind("", onClick = null) }
        style.close()
        requestRows.clear()
        recoveryRows.clear()
        connectionRows.clear()
        brokerRows.clear()
    }
}
