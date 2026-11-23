package app.smallthings.email.feature.mcp.storage

import android.content.Context
import app.smallthings.email.feature.mcp.policy.PolicyRepository
import app.smallthings.email.feature.mcp.policy.PolicyState
import app.smallthings.email.feature.mcp.policy.PolicyStateCodec
import app.smallthings.email.feature.mcp.policy.PolicyUpdate
import java.io.File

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
