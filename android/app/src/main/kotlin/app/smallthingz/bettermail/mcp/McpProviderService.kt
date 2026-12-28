package app.smallthingz.bettermail.mcp

import app.smallthingz.mcp.provider.McpProviderService as SdkProviderService
import app.smallthingz.mcp.provider.McpResourceScope

/** Standard Control SDK owns authenticated Binder transport, private consent,
 * individual tool/account grants, expiry and revocation. Never import legacy
 * handwritten mcp-v2 grants into this ledger. */
class McpProviderService : SdkProviderService() {
    override fun registeredTools() = McpTools.registered(applicationContext)
    override fun requiresResourceSelection() = true

    override fun registeredResources(): List<McpResourceScope> {
        val accounts = McpAccountDirectory.resources(applicationContext)
        val labels = accounts.associate { account ->
            account.id to (safeLabel(account.email) + " · " + safeLabel(account.host))
        }
        val counts = labels.values.groupingBy { it }.eachCount()
        return accounts.map { account ->
            val label = labels.getValue(account.id)
            val distinct = if (counts[label] == 1) label else "$label · ${account.id.take(8)}"
            McpResourceScope(account.id, distinct, "1")
        }
    }

    private fun safeLabel(value: String): String = buildString {
        var at = 0
        while (at < value.length && length < 200) {
            val cp = value.codePointAt(at)
            at += Character.charCount(cp)
            if (!Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT.toInt()
                && cp != 0x2028 && cp != 0x2029) appendCodePoint(cp)
        }
    }.trim().ifBlank { "Account" }
}
