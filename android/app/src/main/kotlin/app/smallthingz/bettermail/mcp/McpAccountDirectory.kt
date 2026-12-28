package app.smallthingz.bettermail.mcp

import android.content.Context
import android.util.AtomicFile
import app.smallthingz.bettermail.Credentials
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

internal data class McpAccountResource(
    val id: String, val email: String, val host: String, val owner: McpAccountScopes.Owner,
)

/** MCP enrollment metadata is deliberately separate from the credential vault.
 * Persist only opaque generation IDs indexed by a digest of local owner identity.
 * Existing legacy MCP grants are not imported. Every sign-in/removal first durably
 * retires the old generation; no stale permission can inherit a re-enrollment. */
internal object McpAccountDirectory {
    private val lock = Any()
    private sealed interface Snapshot {
        data object Unknown : Snapshot
        data object Updating : Snapshot
        data class Ready(val resources: List<McpAccountResource>) : Snapshot
    }
    @Volatile private var snapshot: Snapshot = Snapshot.Unknown

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "mcp-account-scopes-v1"))
    private fun owner(record: JSONObject) =
        McpAccountScopes.owner(record.optString("host"), record.optString("user"))
    private fun key(owner: McpAccountScopes.Owner): String {
        val host = owner.host.toByteArray(Charsets.UTF_8)
        val user = owner.user.toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").apply {
            update(java.nio.ByteBuffer.allocate(4).putInt(host.size).array())
            update(host)
            update(user)
        }.digest().joinToString("") { "%02x".format(it) }
    }

    private fun read(context: Context): Map<String, String> {
        val value = try { JSONObject(String(file(context).readFully(), Charsets.UTF_8)) }
            catch (_: FileNotFoundException) { JSONObject() }
        return value.keys().asSequence().associateWith {
            check(it.matches(Regex("[0-9a-f]{64}")))
            value.getString(it)
        }
    }

    private fun persist(context: Context, previous: Map<String, String>, next: Map<String, String>) {
        if (previous == next) return
        val ledger = file(context)
        val output = ledger.startWrite()
        try {
            output.write(JSONObject(next).toString().toByteArray(Charsets.UTF_8))
            ledger.finishWrite(output)
        } catch (failure: Exception) {
            ledger.failWrite(output)
            throw failure
        }
        check(read(context) == next)
    }

    /** Warm immutable label snapshot. Cold request consults the normal account
     * API, never an additional credential store. During a write, fail closed
     * without waiting on the main-thread final SDK permission check. */
    fun resources(context: Context): List<McpAccountResource> = when (val current = snapshot) {
        is Snapshot.Ready -> current.resources
        Snapshot.Updating -> error("Account permission inventory is temporarily unavailable")
        Snapshot.Unknown -> synchronized(lock) {
            when (val latest = snapshot) {
                is Snapshot.Ready -> latest.resources
                Snapshot.Updating -> error("Account permission inventory is temporarily unavailable")
                Snapshot.Unknown -> {
                    snapshot = Snapshot.Updating
                    try { reconcile(context, Credentials(context).accounts(), null) }
                    catch (failure: Exception) { snapshot = Snapshot.Unknown; throw failure }
                }
            }
        }
    }

    /** Called immediately after the application's ordinary committed vault write.
     * On transient publication failure keep MCP unavailable; do not break login
     * after a credential write has already succeeded. A retired owner remains
     * blocked unless its explicit new sign-in is durably committed. */
    fun committed(context: Context, records: List<JSONObject>, replacement: JSONObject? = null) {
        synchronized(lock) {
            snapshot = Snapshot.Updating
            if (runCatching { reconcile(context, records, replacement?.let(::owner)) }.isFailure)
                snapshot = Snapshot.Unknown
            // Fail closed on a ledger storage problem; a cold read can retry
            // only the durable enrollment state, without silently granting.
        }
    }

    /** Must succeed before the app may replace or remove an account. Revoke
     * even if a consent window is already open: the SDK revalidates its scope
     * snapshot on approval, and the old ID is never recreated. */
    fun retire(context: Context, record: JSONObject) = synchronized(lock) {
        val target = owner(record) ?: return@synchronized
        val prior = snapshot
        snapshot = Snapshot.Updating
        try {
            val previous = read(context)
            persist(context, previous, McpAccountScopes.retire(previous, key(target)))
            snapshot = if (prior is Snapshot.Ready)
                Snapshot.Ready(prior.resources.filterNot { it.owner == target }) else Snapshot.Unknown
        } catch (failure: Exception) {
            snapshot = Snapshot.Unknown
            throw failure
        }
    }

    private fun reconcile(context: Context, records: List<JSONObject>,
                          rotate: McpAccountScopes.Owner?): List<McpAccountResource> {
        val previous = read(context)
        val owners = records.map(::owner)
        val ledger = McpAccountScopes.reconcile(previous, records.mapIndexed { index, record ->
            McpAccountScopes.Entry(owners[index], record.has("pending"), null)
        }, rotate, ::key)
        val result = records.mapIndexedNotNull { index, record ->
            ledger.ids[index]?.let { id ->
                McpAccountResource(id, record.getString("user"), record.getString("host"),
                    checkNotNull(owners[index]))
            }
        }
        persist(context, previous, ledger.slots)
        snapshot = Snapshot.Ready(result)
        return result
    }
}
