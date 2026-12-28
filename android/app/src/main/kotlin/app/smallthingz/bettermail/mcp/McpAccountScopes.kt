package app.smallthingz.bettermail.mcp

import java.util.Locale
import java.util.UUID

/** Account ownership only. Never persist a credential in an MCP descriptor or scope identifier. */
internal object McpAccountScopes {
    internal data class Owner(val host: String, val user: String)
    internal data class Entry(val owner: Owner?, val pending: Boolean, val id: String?)
    internal fun owner(host: String, user: String): Owner? {
        val canonicalHost = host.trim().lowercase(Locale.ROOT)
        val canonicalUser = user.trim()
        return if (canonicalHost.isNotEmpty() && canonicalUser.isNotEmpty() &&
            canonicalHost.none(Char::isISOControl) && canonicalUser.none(Char::isISOControl))
            Owner(canonicalHost, canonicalUser) else null
    }

    private fun valid(id: String?): Boolean = id != null && runCatching {
        val uuid = UUID.fromString(id)
        uuid.version() == 4 && uuid.variant() == 2 && uuid.toString() == id
    }.getOrDefault(false)

    /** Only currently selected scopes may appear in an MCP inventory. */
    fun <T> selected(entries: List<T>, scope: (T) -> String, permits: (String) -> Boolean): List<T> =
        entries.filter { permits(scope(it)) }

    /** Only an existing unique committed owner inherits a unique valid scope ID.
     * Ignore new record IDs (including arbitrary native result metadata), rotate on
     * explicit login/revocation, and never expose an ambiguous or pending record. */
    fun assign(previous: List<Entry>, next: List<Entry>, rotate: Owner? = null,
               fresh: () -> String = { UUID.randomUUID().toString() }): List<String?> {
        val previousReady = previous.filter { !it.pending && it.owner != null }
        val nextReady = next.filter { !it.pending && it.owner != null }
        val previousOwners = previousReady.groupBy { it.owner }
        val nextOwners = nextReady.groupingBy { it.owner }.eachCount()
        val previousIds = previousReady.mapNotNull { it.id }.groupingBy { it }.eachCount()
        val used = mutableSetOf<String>()
        val retired = previousIds.keys
        return next.map { entry ->
            val owner = entry.owner
            if (entry.pending || owner == null || nextOwners[owner] != 1) return@map null
            val old = previousOwners[owner]?.singleOrNull()?.id
            if (owner != rotate && valid(old) && previousIds[old] == 1 && used.add(checkNotNull(old))) {
                return@map old
            }
            // A random collision must fail closed rather than resurrect any retired permission.
            val generated = fresh()
            check(valid(generated) && generated !in retired && used.add(generated))
            generated
        }
    }

    private const val RETIRED = "retired"
    internal data class Ledger(val slots: Map<String, String>, val ids: List<String?>)

    fun retire(previous: Map<String, String>, key: String): Map<String, String> =
        previous + (key to RETIRED)

    /** Reconcile a committed account inventory against durable generations.
     * Retired owners remain blocked while still present, until their explicit
     * next login; a confirmed absence drops the tombstone. No input ID grants
     * authority, and a prior generation cannot be reused on this transition. */
    fun reconcile(previous: Map<String, String>, current: List<Entry>, rotate: Owner? = null,
                  key: (Owner) -> String, fresh: () -> String = { UUID.randomUUID().toString() }): Ledger {
        val counts = previous.values.groupingBy { it }.eachCount()
        val before = current.map { entry ->
            entry.copy(id = entry.owner?.let { previous[key(it)] }
                ?.takeUnless { it == RETIRED || counts[it] != 1 })
        }
        val next = before.map { entry ->
            val owner = entry.owner
            if (owner != null && owner != rotate && previous[key(owner)] == RETIRED)
                entry.copy(pending = true, id = null)
            else entry
        }
        val assigned = assign(before, next, rotate) {
            fresh().also { check(it !in previous.values) }
        }
        val ready = current.mapIndexedNotNull { index, entry ->
            assigned[index]?.let { checkNotNull(entry.owner) to it }
        }.toMap()
        val persisted = buildMap {
            current.mapNotNull { it.owner }.toSet().forEach { owner ->
                val ownerKey = key(owner)
                val resource = ready[owner]
                if (resource != null) put(ownerKey, resource)
                else if (previous.containsKey(ownerKey) ||
                    before.count { it.owner == owner && !it.pending } > 1) put(ownerKey, RETIRED)
            }
        }
        return Ledger(persisted, assigned)
    }

}
