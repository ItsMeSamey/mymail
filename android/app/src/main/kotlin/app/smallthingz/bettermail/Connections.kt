package app.smallthingz.bettermail

import androidx.lifecycle.lifecycleScope
import app.smallthingz.bettermail.mcp.Grant
import app.smallthingz.bettermail.mcp.McpTools
import app.smallthingz.bettermail.mcp.Pairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ConnectionRow(val title: String, val detail: String, val action: (() -> Unit)? = null)

internal fun MainActivity.connections() {
    lifecycleScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                Pairing.grants(applicationContext).sortedBy { it.label.lowercase() } to
                    McpTools.accounts(applicationContext)
            }
        }
        if (isFinishing || isDestroyed) return@launch
        val (grants, accounts) = result.getOrElse {
            settingsSheet(false, listOf(ConnectionRow("Could not load connections", "Try again") { connections() }))
            return@launch
        }
        if (grants.isEmpty()) {
            settingsSheet(false, listOf(ConnectionRow("No connections", "Request a connection from your agent app.")))
            return@launch
        }
        fun Grant.accountLabel() = accounts[account] ?: "Account unavailable"
        settingsSheet(false, grants.map { grant ->
            val label = grant.label.ifBlank { grant.packageName }
            val detail = listOf(grant.packageName, grant.accountLabel()).filter { it != label }.joinToString("\n")
            ConnectionRow(label, detail) {
                MailSheet(this@connections)
                    .setTitle("Revoke access?")
                    .setMessage("${grant.packageName} will lose access to ${grant.accountLabel()}.")
                    .setNegativeButton("Cancel") { _, _ -> connections() }
                    .setOnCancelListener { connections() }
                    .setPositiveButton("Revoke") { _, _ ->
                        lifecycleScope.launch {
                            val revoked = withContext(Dispatchers.IO) {
                                runCatching { Pairing.revoke(applicationContext, grant) }.getOrDefault(false)
                            }
                            if (!revoked) notice("Could not revoke this connection.")
                            connections()
                        }
                    }.show()
            }
        })
    }
}
