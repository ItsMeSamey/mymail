package app.smallthingz.bettermail

/** Explicit, already-confirmed mailbox operations only. No credentials,
 * arbitrary request JSON, transport/session handles, or relative row indices. */
internal enum class RefreshMutation(val wire: String, val needsTarget: Boolean = false) {
    READ("read"), UNREAD("unread"), STAR("star"), UNSTAR("unstar"),
    TRASH("trash"), MOVE("move", true), COPY("copy", true);
    companion object {
        fun parse(value: String?) = entries.singleOrNull { it.wire == value }
    }
}

internal data class QueuedMailboxMutation(
    val operation: RefreshMutation,
    val keys: List<String>,
    val targetKey: String?,
) {
    private fun uniqueIndex(values: List<String?>, key: String): Int? {
        var found = -1
        for ((index, value) in values.withIndex()) {
            if (value != key) continue
            if (found >= 0) return null
            found = index
        }
        return found.takeIf { it >= 0 }
    }

    // Validate once at admission and again on the refreshed snapshot. Never
    // stop at the last match: a later duplicate invalidates the entire batch.
    private fun matchesRows(rows: List<String?>): Boolean {
        if (keys.isEmpty() || keys.size > rows.size) return false
        if (keys.size == 1) return keys[0].isNotEmpty() && uniqueIndex(rows, keys[0]) != null
        val seen = HashMap<String, Boolean>(keys.size)
        for (key in keys) if (key.isEmpty() || seen.put(key, false) != null) return false
        var remaining = keys.size
        for (row in rows) {
            if (row == null) continue
            when (seen[row]) {
                null -> continue
                true -> return false
                false -> {
                    seen[row] = true
                    remaining--
                }
            }
        }
        return remaining == 0
    }

    fun resolve(rows: List<String?>, folders: List<String?>, trashAvailable: Boolean = true): Int? {
        if (operation == RefreshMutation.TRASH && !trashAvailable) return null
        if (!matchesRows(rows)) return null
        if (!operation.needsTarget) return if (targetKey == null) NO_TARGET else null
        val key = targetKey?.takeIf(String::isNotEmpty) ?: return null
        return uniqueIndex(folders, key)
    }
    companion object { const val NO_TARGET = -1 }
}

/** Main-thread, bounded FIFO. A successful live, exact source->target refresh
 * grants admission to revalidate queued intents, never permission to blindly
 * replay them. Each subsequent mutation still requires a fresh exact mailbox
 * and unique current message/destination identities. */
internal class RefreshMailboxMutations(private val limit: Int = 8) {
    private val pending = ArrayDeque<QueuedMailboxMutation>()
    private var expected: MailNavigationScope? = null
    private var reader = -1L
    private var ready = false
    val isEmpty get() = pending.isEmpty()

    fun offer(scope: MailNavigationScope, readerEpoch: Long, mutation: QueuedMailboxMutation): Boolean {
        if (ready || pending.size >= limit || scope.unified || scope.owner == null ||
            scope.folderKey.isNullOrEmpty() || scope.pageNumber == null) return false
        val prior = expected
        if (prior != null && (prior.snapshot !== scope.snapshot || !prior.samePage(scope) || reader != readerEpoch)) return false
        if (prior == null) { expected = scope; reader = readerEpoch }
        pending.addLast(mutation.copy(keys = mutation.keys.toList()))
        return true
    }

    fun authorize(scope: MailNavigationScope, exactOrigin: Any?, readerEpoch: Long, liveMailbox: Boolean): Boolean {
        val prior = expected ?: return false
        ready = liveMailbox && reader == readerEpoch && prior.snapshot === exactOrigin && prior.samePage(scope)
        if (!ready) clear()
        return ready
    }

    fun mayDrain(scope: MailNavigationScope, readerEpoch: Long, liveMailbox: Boolean): Boolean =
        ready && liveMailbox && reader == readerEpoch && expected?.samePage(scope) == true

    fun take(): QueuedMailboxMutation? {
        if (!ready) return null
        val item = pending.removeFirstOrNull()
        if (pending.isEmpty()) clear()
        return item
    }

    fun clear() { pending.clear(); expected = null; reader = -1; ready = false }
}
