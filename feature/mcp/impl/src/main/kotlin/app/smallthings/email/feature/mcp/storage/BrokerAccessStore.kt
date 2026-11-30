package app.smallthings.email.feature.mcp.storage

import android.content.Context
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.protocol.McpJson
import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import java.security.SecureRandom

/** Bootstrap grants permit connection requests, never access to mail by themselves. */
internal class BrokerAccessStore(
    private val persistence: BrokerGrantPersistence,
    private val now: () -> Long = System::currentTimeMillis,
    private val newNonce: () -> String = { ByteArray(32).also(SecureRandom()::nextBytes).hex() },
) {
    constructor(context: Context, now: () -> Long = System::currentTimeMillis) : this(
        object : BrokerGrantPersistence {
            private val application = context.applicationContext
            private val file by lazy {
                DurableJsonFile(File(application.noBackupFilesDir, "email-mcp/brokers.json"), 256 * 1024, 10_000)
            }
            override fun read(): Map<String, Any?>? = file.read()
            override fun write(value: Map<String, Any?>) = file.write(value)
        },
        now,
    )

    @Volatile private var grants: Map<String, BrokerGrant>? = null
    private var generation = 0L
    private val pending = linkedMapOf<String, BrokerConsentTicket>()
    @Volatile private var unavailable = false

    @Synchronized
    fun allowed(caller: CallerIdentity): Boolean = records()[key(caller)]?.let {
        it.allowed && it.caller == caller
    } == true

    /** Older bootstrap grants allowed connection requests only. */
    @Synchronized
    fun hasFullAccess(caller: CallerIdentity): Boolean = records()[key(caller)]?.let {
        it.allowed && it.fullAccess && it.caller == caller
    } == true

    /** No loading, hashing or storage lock on the main-thread navigation gate. */
    fun hasCachedGrant(caller: CallerIdentity): Boolean =
        !unavailable && grants?.values?.any { it.allowed && it.caller == caller } == true

    @Synchronized
    fun grantsForLocalUi(): List<BrokerGrant> = records().values.toList()

    @Synchronized
    fun request(caller: CallerIdentity, label: String): BrokerConsentTicket {
        records()
        expire()
        pending.values.firstOrNull { it.caller == caller }?.let { return it }
        if (pending.size >= 16) fail(PolicyError.LIMIT_REACHED)
        val nonce = newNonce()
        require(nonce.length == 64 && nonce.all { it in '0'..'9' || it in 'a'..'f' })
        if (nonce in pending) fail(PolicyError.CONFLICT)
        val copied = caller.copy(signerDigests = caller.signerDigests.toList())
        val safeLabel = label.take(256).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        return BrokerConsentTicket(nonce, copied, safeLabel, now() + 10 * 60_000L).also { pending[nonce] = it }
    }

    @Synchronized
    fun consent(nonce: String): BrokerConsentTicket? {
        expire()
        return pending[nonce]
    }

    @Synchronized
    fun pendingForLocalUi(): List<BrokerConsentTicket> {
        expire()
        return pending.values.toList()
    }

    /**
     * Trusted local coordinator first invalidates each caller's old mail connections and open
     * requests OUTSIDE this monitor, then supplies these exact revoked revisions. Never call the
     * policy engine from inside this store: policy authorization reads allowed() under its own lock.
     */
    @Synchronized
    fun approve(nonce: String, cleanedRevoked: Map<String, Long> = emptyMap()): BrokerGrant {
        expire()
        val ticket = pending[nonce] ?: fail(PolicyError.EXPIRED)
        val old = records()
        val certified = cleanedRevoked.toMap()
        for ((id, revision) in certified) {
            val row = old[id] ?: fail(PolicyError.CONFLICT)
            if (row.allowed || row.revision != revision) fail(PolicyError.CONFLICT)
        }
        val retained = old - certified.keys
        val id = key(ticket.caller)
        if (id !in retained && retained.size >= 64) fail(PolicyError.LIMIT_REACHED)
        val revision = nextGeneration()
        val grant = BrokerGrant(id, ticket.caller, ticket.label, revision, allowed = true, fullAccess = true)
        save(retained + (id to grant), revision)
        val reclaimedCallers = certified.keys.mapNotNull { old[it]?.caller }.toSet()
        pending.entries.removeAll { it.key == nonce || it.value.caller in reclaimedCallers }
        return grant
    }

    @Synchronized
    fun deny(nonce: String) {
        pending.remove(nonce)
    }

    @Synchronized
    fun revoke(id: String, expectedRevision: Long): BrokerGrant {
        val old = records()
        val grant = old[id] ?: fail(PolicyError.NOT_FOUND)
        if (grant.revision != expectedRevision) fail(PolicyError.CONFLICT)
        val revision = nextGeneration()
        val revoked = grant.copy(revision = revision, allowed = false)
        save(old + (id to revoked), revision)
        pending.entries.removeAll { it.value.caller == grant.caller }
        return revoked
    }

    private fun nextGeneration(): Long {
        if (generation == Long.MAX_VALUE) fail(PolicyError.LIMIT_REACHED)
        return generation + 1
    }

    private fun expire() {
        val time = now()
        pending.entries.removeAll { it.value.expiresAt <= time }
    }

    private fun records(): Map<String, BrokerGrant> {
        if (unavailable) throw McpStorageException()
        grants?.let { return it }
        return try {
            val root = persistence.read()
            var loadedGeneration = 0L
            val decoded = if (root == null) emptyMap() else {
                // The original staged format never pruned rows, so its maximum safely seeds generation.
                require(root.keys == setOf("grants") || root.keys == setOf("grants", "revision"))
                val rows = root["grants"] as? List<*> ?: error("Invalid broker store")
                require(rows.size <= 64)
                val result = linkedMapOf<String, BrokerGrant>()
                for (item in rows) {
                    val row = objectMap(item)
                    val fields = setOf("caller", "label", "revision", "allowed")
                    require(row.keys == fields || row.keys == fields + "full_access")
                    val who = decodeCaller(objectMap(row["caller"]))
                    val label = row["label"] as? String ?: error("Invalid label")
                    require(label.length <= 256)
                    val revision = longValue(row["revision"]).also { require(it > 0) }
                    val allowed = row["allowed"] as? Boolean ?: error("Invalid grant")
                    val fullAccess = if ("full_access" in row) {
                        row["full_access"] as? Boolean ?: error("Invalid scope")
                    } else false
                    val id = key(who)
                    require(id !in result)
                    result[id] = BrokerGrant(id, who, label, revision, allowed, fullAccess)
                    loadedGeneration = maxOf(loadedGeneration, revision)
                }
                if ("revision" in root) {
                    val storedGeneration = longValue(root["revision"])
                    require(storedGeneration >= loadedGeneration && storedGeneration >= 0)
                    loadedGeneration = storedGeneration
                }
                result
            }
            generation = loadedGeneration
            decoded.also { grants = it }
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }
    }

    private fun save(next: Map<String, BrokerGrant>, nextGeneration: Long) {
        try {
            persistence.write(mapOf(
                "revision" to nextGeneration,
                "grants" to next.values.map {
                    mapOf("caller" to encodeCaller(it.caller), "label" to it.label,
                        "revision" to it.revision, "allowed" to it.allowed, "full_access" to it.fullAccess)
                },
            ))
            generation = nextGeneration
            grants = next
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }
    }

    companion object {
        fun key(caller: CallerIdentity): String =
            MessageDigest.getInstance("SHA-256").digest(McpJson.encode(encodeCaller(caller), true).toByteArray()).hex()

        private fun fail(code: PolicyError): Nothing = throw McpPolicyException(code)

        private fun encodeCaller(caller: CallerIdentity): Map<String, Any?> = mapOf(
            "uid" to caller.uid, "package" to caller.packageName,
            "installed" to caller.firstInstallTime, "signers" to caller.signerDigests,
        )

        private fun decodeCaller(row: Map<String, Any?>): CallerIdentity {
            require(row.keys == setOf("uid", "package", "installed", "signers"))
            val signers = (row["signers"] as? List<*>)?.map { it as? String ?: error("Invalid signer") }
                ?: error("Missing signers")
            return CallerIdentity(
                Math.toIntExact(longValue(row["uid"])),
                row["package"] as? String ?: error("Missing package"),
                longValue(row["installed"]), signers,
            )
        }

        private fun longValue(value: Any?): Long =
            (value as? Number)?.toString()?.let(::BigDecimal)?.longValueExact() ?: error("Invalid number")

        @Suppress("UNCHECKED_CAST")
        private fun objectMap(value: Any?): Map<String, Any?> = value as? Map<String, Any?> ?: error("Invalid object")

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
