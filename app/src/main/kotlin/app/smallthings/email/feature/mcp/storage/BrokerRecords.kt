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

/** A recently seen installation, with no pending consent or permission. Process-local only. */
internal class AvailableBroker(val selector: String, val caller: CallerIdentity, val expiresAt: Long)

internal class BrokerConsentTicket(
    val nonce: String,
    val caller: CallerIdentity,
    val label: String,
    val expiresAt: Long,
    val revision: Long,
) {
    override fun toString(): String = "BrokerConsentTicket(<private consent>)"
}

/** Durable write must complete before return; failures leave authorization unavailable. */
internal interface BrokerGrantPersistence {
    fun read(): Map<String, Any?>?
    fun write(value: Map<String, Any?>)
}

internal data class BrokerWireHistory(
    val issued: Long = 0,
    val revokedThrough: Long = 0,
    val approved: Long = 0,
    val cleanupPendingFor: Long = 0,
) {
    init {
        require(revokedThrough in 0..issued)
        require(approved == 0L || (approved > revokedThrough && approved <= issued))
        require(cleanupPendingFor in 0..revokedThrough)
        require(cleanupPendingFor == 0L || approved == 0L)
    }

    fun encode() = mapOf(
        "issued" to issued, "revoked_through" to revokedThrough,
        "approved" to approved, "cleanup_pending_for" to cleanupPendingFor,
    )
}
