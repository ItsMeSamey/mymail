package app.smallthings.email.feature.mcp.api

fun interface McpAccountRemoval {
    fun remove(accountId: String, removeAccount: () -> Unit)
}
