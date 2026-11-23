package app.smallthings.email.feature.mcp.android

import android.app.PendingIntent

internal interface McpEndpoint {
    suspend fun hasAccess(caller: AndroidCallerIdentity): Boolean
    suspend fun requestConsent(caller: AndroidCallerIdentity): PendingIntent?
    suspend fun rpc(caller: AndroidCallerIdentity, message: String): String
    suspend fun runOperation(operationId: String)
}
