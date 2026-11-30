package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.policy.CallerIdentity

internal data class BrokerGrant(
    val id: String,
    val caller: CallerIdentity,
    val label: String,
    val revision: Long,
    val allowed: Boolean,
    val fullAccess: Boolean = false,
)

internal class BrokerConsentTicket(
    val nonce: String,
    val caller: CallerIdentity,
    val label: String,
    val expiresAt: Long,
) {
    override fun toString(): String = "BrokerConsentTicket(<private consent>)"
}

/** Durable write must complete before return; failures leave authorization unavailable. */
internal interface BrokerGrantPersistence {
    fun read(): Map<String, Any?>?
    fun write(value: Map<String, Any?>)
}
