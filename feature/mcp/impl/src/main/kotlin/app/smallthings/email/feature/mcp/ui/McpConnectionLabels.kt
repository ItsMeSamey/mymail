package app.smallthings.email.feature.mcp.ui

import android.content.Context
import app.smallthings.email.feature.mcp.impl.R

internal data class McpConnectionLabels(val broker: String, val reference: String?) {
    fun rowDetail(): String = if (reference == null) broker else "$broker\n$reference"
}

/** Uses a stable, noncredential reference only when connection names and app metadata overlap. */
internal fun Context.connectionLabels(
    connection: McpUiConnection,
    connections: List<McpUiConnection>,
): McpConnectionLabels {
    val peers = connections.filter {
        it.id != connection.id && it.name == connection.name && it.broker.label == connection.broker.label
    }
    val broker = if (peers.any { it.broker.packageName != connection.broker.packageName }) {
        getString(R.string.mcp_connection_broker_package, connection.broker.label, connection.broker.packageName)
    } else {
        connection.broker.label
    }
    val sharedBroker = peers.filter { it.broker.packageName == connection.broker.packageName }
    if (sharedBroker.isEmpty()) return McpConnectionLabels(broker, reference = null)

    val id = connection.id
    val length = (minOf(8, id.length)..id.length).firstOrNull { size ->
        sharedBroker.none { it.id.takeLast(size) == id.takeLast(size) }
    } ?: id.length
    return McpConnectionLabels(broker, getString(R.string.mcp_connection_reference, id.takeLast(length)))
}
