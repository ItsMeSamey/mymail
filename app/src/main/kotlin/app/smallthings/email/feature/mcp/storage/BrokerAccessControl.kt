package app.smallthings.email.feature.mcp.storage

import android.content.Context
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.policy.PolicyRepository
import app.smallthings.email.feature.mcp.policy.PolicyState
import app.smallthings.email.feature.mcp.policy.PolicyStateCodec
import app.smallthings.email.feature.mcp.policy.PolicyUpdate
import app.smallthings.email.feature.mcp.protocol.McpJson
import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import java.security.SecureRandom

/** Caller holds the policy fence. A legacy transport-only grant is insufficient without its mail approval. */
internal fun McpPolicyEngine.legacyAwareHistory(brokers: BrokerAccessStore, caller: CallerIdentity): BrokerWireHistory {
    val state = brokers.history(caller)
    return if (state.issued == 0L && brokers.allowed(caller) && hasSessionApproval(caller)) {
        brokers.adoptLegacyApproval(caller)
    } else state
}

/** Caller holds the policy revocation fence through the broker denial and these two durable commits. */
internal fun McpPolicyEngine.retireBrokerSessions(brokers: BrokerAccessStore, caller: CallerIdentity) {
    revokeCallerLocally(caller)
    val marker = brokers.history(caller).cleanupPendingFor
    if (marker != 0L) brokers.finishCleanup(caller, marker)
}

/** One process-wide instance. Construction does no I/O; initialize/use on the provider's worker. */
internal class AtomicPolicyRepository(context: Context) : PolicyRepository {
    private val application = context.applicationContext
    private val file by lazy {
        DurableJsonFile(
            File(application.noBackupFilesDir, "email-mcp/policy.json"),
            Math.toIntExact(PolicyStateCodec.MAX_JOURNAL_BYTES),
            1_000_000,
        )
    }
    private var current: PolicyState? = null
    private var unavailable = false

    @Synchronized
    override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T {
        if (unavailable) throw McpStorageException()
        val before = current ?: try {
            file.read()?.let(PolicyStateCodec::fromMap) ?: PolicyState()
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }.also { current = it }
        val update = change(before)
        if (update.state !== before && update.state != before) {
            try {
                file.write(PolicyStateCodec.toMap(update.state))
            } catch (_: Exception) {
                unavailable = true
                throw McpStorageException()
            }
            current = update.state
        }
        return update.value
    }
}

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
                DurableJsonFile(File(application.noBackupFilesDir, "email-mcp/brokers.json"), 512 * 1024, 20_000)
            }
            override fun read(): Map<String, Any?>? = file.read()
            override fun write(value: Map<String, Any?>) = file.write(value)
        },
        now,
    )

    @Volatile private var grants: Map<String, BrokerGrant>? = null
    private var generation = 0L
    private var wire = emptyMap<String, BrokerWireHistory>()
    private val available = linkedMapOf<String, AvailableBroker>()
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

    /** On older Android, Control directs the user to Mail. An observed caller is only a UI choice. */
    @Synchronized
    fun observe(caller: CallerIdentity): Boolean {
        expire()
        if (available.values.any { it.caller == caller } || pending.values.any { it.caller == caller }) return false
        val selector = newNonce()
        if (selector in available || selector in pending) return false
        if (available.size == 16) available.remove(available.keys.first())
        available[selector] = AvailableBroker(selector, caller.copy(signerDigests = caller.signerDigests.toList()), now() + 10 * 60_000L)
        return true
    }

    @Synchronized
    fun availableForLocalUi(): List<AvailableBroker> {
        expire()
        return available.values.toList()
    }

    @Synchronized
    fun reviewAvailable(selected: AvailableBroker, label: String): BrokerConsentTicket {
        expire()
        if (available[selected.selector] !== selected) fail(PolicyError.EXPIRED)
        return request(selected.caller, label)
    }

    /** An explicit review reuses only a still-live ticket for this exact installation. */
    @Synchronized
    fun request(caller: CallerIdentity, label: String): BrokerConsentTicket {
        expire()
        return pending.values.firstOrNull { it.caller == caller } ?: issueConsent(caller, label)
    }

    @Synchronized
    fun issueConsent(caller: CallerIdentity, label: String): BrokerConsentTicket {
        expire()
        val id = key(caller)
        val previous = history(caller)
        val next = nextIssuance(id, previous)
        val ticket = newTicket(caller, label, next)
        save(records(), generation, wire + (id to previous.copy(issued = next)))
        pending.entries.removeAll { it.value.caller == caller }
        available.entries.removeAll { it.value.caller == caller }
        pending[ticket.nonce] = ticket
        return ticket
    }

    private fun nextIssuance(id: String, previous: BrokerWireHistory): Long {
        val rows = records()
        if (previous.issued == Long.MAX_VALUE ||
            (id !in wire && id !in rows && (wire.keys + rows.keys).size >= MAX_HISTORIES)
        ) fail(PolicyError.LIMIT_REACHED)
        return previous.issued + 1
    }

    private fun newTicket(caller: CallerIdentity, label: String, revision: Long): BrokerConsentTicket {
        if (pending.size >= 16 && pending.values.none { it.caller == caller }) fail(PolicyError.LIMIT_REACHED)
        val nonce = newNonce()
        require(nonce.length == 64 && nonce.all { it in '0'..'9' || it in 'a'..'f' })
        if (nonce in pending || nonce in available) fail(PolicyError.CONFLICT)
        val copied = caller.copy(signerDigests = caller.signerDigests.toList())
        val safeLabel = label.take(256).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        return BrokerConsentTicket(nonce, copied, safeLabel, now() + 10 * 60_000L, revision)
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
        val history = history(ticket.caller)
        val approval = ticket.revision
        if (ticket.revision != history.issued || approval <= history.revokedThrough ||
            (history.cleanupPendingFor != 0L && id !in certified)
        ) {
            fail(PolicyError.CONFLICT)
        }
        val cleaned = wire.toMutableMap()
        for (retired in certified.keys) {
            cleaned[retired]?.let { cleaned[retired] = it.copy(cleanupPendingFor = 0) }
        }
        cleaned[id] = history.copy(issued = approval, approved = approval, cleanupPendingFor = 0)
        val next = retained + (id to grant)
        checkAdmissionBudget(next)
        save(next, revision, cleaned)
        pending.remove(nonce)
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
        val state = history(grant.caller)
        revokeThrough(grant.caller, state.issued)
        // A bootstrap-only legacy row can be locally disabled even though it never granted mail access.
        val current = records().getValue(id)
        if (!current.allowed) return current
        val retired = current.copy(revision = nextGeneration(), allowed = false)
        save(records() + (id to retired), retired.revision, wire)
        pending.entries.removeAll { it.value.caller == grant.caller }
        return retired
    }

    @Synchronized
    fun history(caller: CallerIdentity): BrokerWireHistory {
        records()
        return wire[key(caller)] ?: BrokerWireHistory()
    }

    /** Called under the policy lock after verifying effective approval in the legacy session journal. */
    @Synchronized
    fun adoptLegacyApproval(caller: CallerIdentity): BrokerWireHistory {
        val rows = records()
        val id = key(caller)
        val row = rows[id] ?: fail(PolicyError.DENIED)
        if (!row.allowed || row.caller != caller || id in wire) fail(PolicyError.CONFLICT)
        val adopted = BrokerWireHistory(issued = 1, approved = 1)
        save(rows, generation, wire + (id to adopted))
        return adopted
    }

    @Synchronized
    fun revokeThrough(caller: CallerIdentity, cutoff: Long): BrokerWireHistory {
        val old = records()
        val id = key(caller)
        val before = wire[id] ?: BrokerWireHistory()
        if (cutoff !in 0..before.issued) fail(PolicyError.DENIED)
        if (cutoff == before.issued) available.entries.removeAll { it.value.caller == caller }
        if (cutoff <= before.revokedThrough) return before
        val retire = before.approved != 0L && before.approved <= cutoff
        val revision = if (retire) nextGeneration() else generation
        val rows = if (retire) old + (id to old.getValue(id).copy(revision = revision, allowed = false)) else old
        val after = before.copy(
            revokedThrough = cutoff,
            approved = if (retire) 0 else before.approved,
            cleanupPendingFor = if (retire) before.approved else before.cleanupPendingFor,
        )
        save(rows, revision, wire + (id to after))
        pending.entries.removeAll { it.value.caller == caller && it.value.revision <= cutoff }
        return after
    }

    /** Called under the policy fence after the matching principal's old authority is durably retired. */
    @Synchronized
    fun finishCleanup(caller: CallerIdentity, expected: Long) {
        val rows = records()
        val id = key(caller)
        val before = wire[id] ?: fail(PolicyError.NOT_FOUND)
        if (expected == 0L || before.cleanupPendingFor != expected || rows[id]?.allowed != false) {
            fail(PolicyError.CONFLICT)
        }
        save(rows, generation, wire + (id to before.copy(cleanupPendingFor = 0)))
    }

    private fun nextGeneration(): Long {
        if (generation == Long.MAX_VALUE) fail(PolicyError.LIMIT_REACHED)
        return generation + 1
    }

    private fun expire() {
        val time = now()
        available.entries.removeAll { it.value.expiresAt <= time }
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
                require(root.keys == setOf("grants") || root.keys == setOf("grants", "revision") ||
                    root.keys == setOf("grants", "revision", "wire"))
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
            wire = if (root != null && "wire" in root) {
                val entries = objectMap(root["wire"])
                require((entries.keys + decoded.keys).size <= MAX_HISTORIES && entries.keys.containsAll(decoded.filterValues { it.allowed && it.fullAccess }.keys))
                entries.mapValues { (id, raw) ->
                    require(id.matches(Regex("[0-9a-f]{64}")))
                    val fields = objectMap(raw)
                    require(fields.keys == setOf("issued", "revoked_through", "approved", "cleanup_pending_for"))
                    BrokerWireHistory(
                        longValue(fields["issued"]), longValue(fields["revoked_through"]),
                        longValue(fields["approved"]), longValue(fields["cleanup_pending_for"]),
                    ).also {
                        require(it.issued > 0)
                        require(it.approved == 0L || decoded[id]?.allowed == true)
                        require(it.approved > 0L || decoded[id]?.let { row -> row.allowed && row.fullAccess } != true)
                        require(it.cleanupPendingFor == 0L || decoded[id]?.allowed == false)
                    }
                }
            } else decoded.filterValues { it.allowed && it.fullAccess }.mapValues {
                BrokerWireHistory(issued = 1, approved = 1)
            }
            generation = loadedGeneration
            decoded.also { grants = it }
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }
    }

    private fun encodeRows(rows: Collection<BrokerGrant>, reserve: Boolean = false) = rows.map {
        mapOf("caller" to encodeCaller(it.caller), "label" to it.label,
            "revision" to if (reserve) Long.MAX_VALUE else it.revision,
            "allowed" to (!reserve && it.allowed), "full_access" to (!reserve && it.fullAccess))
    }

    /** Reserve maximum-width counters and the longer denial boolean for every retained row. */
    private fun checkAdmissionBudget(next: Map<String, BrokerGrant>) {
        val projected = mapOf("revision" to Long.MAX_VALUE, "grants" to encodeRows(next.values, reserve = true))
        val fits = try {
            McpJson.parseObject(McpJson.encode(projected), 256 * 1024, 10_000)
            true
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!fits) fail(PolicyError.LIMIT_REACHED)
    }

    private fun save(next: Map<String, BrokerGrant>, nextGeneration: Long, history: Map<String, BrokerWireHistory>) {
        try {
            persistence.write(mapOf(
                "revision" to nextGeneration, "grants" to encodeRows(next.values),
                "wire" to history.mapValues { it.value.encode() },
            ))
            wire = history
            generation = nextGeneration
            grants = next
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }
    }

    companion object {
        private const val MAX_HISTORIES = 512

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
