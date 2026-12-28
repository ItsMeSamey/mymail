package app.smallthingz.bettermail.mcp

import android.content.Context
import app.smallthingz.mcp.provider.McpProviderService as SdkProviderService

/** Local settings inventory only. No account credentials, resource wildcard or client claims. */
internal object McpConnections {
    data class Grant(val installationKey: String, val packageName: String,
                     val accounts: List<String>, val tools: List<String>)

    fun grants(context: Context): List<Grant> {
        // Local revocation must remain usable if account metadata is temporarily
        // unavailable. Missing display labels never broaden provider access.
        val accounts = runCatching {
            McpAccountDirectory.resources(context).associate { it.id to "${it.email} · ${it.host}" }
        }.getOrDefault(emptyMap())
        return SdkProviderService.approvedClients(context, McpProviderService::class.java).map { approval ->
            Grant(approval.installationKey, approval.packageName,
                approval.resourceNames.map { accounts[it] ?: "Account unavailable" },
                approval.scopeNames)
        }
    }

    fun revoke(context: Context, grant: Grant): Boolean =
        runCatching {
            SdkProviderService.revokeClient(context, McpProviderService::class.java, grant.installationKey)
        }.isSuccess
}
