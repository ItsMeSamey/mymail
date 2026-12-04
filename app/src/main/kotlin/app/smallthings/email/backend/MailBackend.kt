package app.smallthings.email.backend

import app.smallthings.email.core.common.exception.MessagingException

internal object MailBackend {
    private external fun imapPlanV1(ids: LongArray, tokenByteBudget: Long): String?

    fun imapCommands(prefix: String, suffix: String, ids: Set<Long>, lengthLimit: () -> Int): List<String> {
        require(ids.isNotEmpty()) { "groupIds() must be called with non-empty set of IDs" }
        // The original grouper rejected these inputs before the capability lookup
        // could open a connection. Preserve that ordering at the transport boundary.
        require(ids.size != 2 || -1L !in ids || 0L !in ids) { "Must have at least one ID" }
        val ending = if (suffix.isEmpty()) "" else " $suffix"
        val budget = lengthLimit().toLong() - prefix.toByteArray().size - 1 - ending.toByteArray().size
        val plan = try {
            MailNativeLibrary.load()
            imapPlanV1(ids.toLongArray(), budget)
        } catch (error: UnsatisfiedLinkError) {
            throw MessagingException("IMAP command planner unavailable", error)
        } ?: throw MessagingException("IMAP command exceeds the maximum length for a single UID or range")

        return buildList {
            var start = 0
            while (start < plan.length) {
                val stop = plan.indexOf('\n', start).let { if (it < 0) plan.length else it }
                add(buildString {
                    append(prefix).append(' ').append(plan, start, stop).append(ending)
                })
                start = stop + 1
            }
        }
    }
}
