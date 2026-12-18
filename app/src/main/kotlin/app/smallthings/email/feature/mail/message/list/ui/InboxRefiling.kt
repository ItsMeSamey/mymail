package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId

internal object InboxRefiling {
    init { MailNativeLibrary.load() }

    enum class Operation(val wire: Int) { COPY(0), MOVE(1) }
    enum class Dispatch { Copy, CopyThreads, Move, MoveThreads }

    private external fun confirmationsV1(): ByteArray
    private val confirmations by lazy { confirmationsV1().also { check(it.size == 5) } }
    fun confirmation(slot: Int): Int = confirmations[slot].toInt()

    private external fun completionV2(
        expected: Int, reply: Int, matches: Boolean, channel: Int, destination: Long, rows: Int, deleteProof: Boolean,
    ): Int
    private external fun partitionV1(rows: LongArray, destination: Long, operation: Int, grouped: Boolean): Long

    fun completion(
        expected: InboxPendingActions.Kind, reply: InboxPendingActions.Kind, matches: Boolean,
        channel: InboxPendingActions.Channel, destination: Long?, rows: Int, deleteProof: Boolean,
    ): InboxPendingActions.Outcome =
        InboxPendingActions.Outcome.entries.getOrNull(
            completionV2(expected.wire, reply.wire, matches, channel.wire, destination ?: 0L, rows, deleteProof),
        ) ?: InboxPendingActions.Outcome.Ignore

    // Account identity and request tokens stay in the Android owner.
    fun commonAccount(rows: List<MessageReference>): AccountId? {
        val first = rows.firstOrNull()?.accountId ?: return null
        return first.takeIf { rows.all { row -> row.accountId == first } }
    }

    fun plan(rows: List<MessageReference>, destination: Long, operation: Operation, grouped: Boolean): Plan? {
        if (rows.isEmpty()) return null
        val order = LongArray(rows.size) { rows[it].folderId }
        val result = partitionV1(order, destination, operation.wire, grouped)
        val used = result.toInt()
        val dispatch = Dispatch.entries.getOrNull((result ushr 32).toInt())
        if (used !in 1..rows.size || dispatch == null) return null
        return Plan(rows, order, used, dispatch)
    }

    class Plan internal constructor(
        private val rows: List<MessageReference>,
        private val order: LongArray,
        private val size: Int,
        val dispatch: Dispatch,
    ) {
        fun forEachBatch(visit: (Long, List<MessageReference>) -> Unit) {
            var start = 0
            while (start < size) {
                val end = (order[start] ushr 32).toInt()
                check(end > start && end <= size)
                val batch = List(end - start) { rows[order[start + it].toInt()] }
                visit(batch.first().folderId, batch)
                start = end
            }
        }
    }
}
