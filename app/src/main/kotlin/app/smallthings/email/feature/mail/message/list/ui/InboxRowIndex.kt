package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary

/** Immutable row positions keyed by exact message ID. Banner and footer rows have separate identities. */
internal class InboxRowIndex private constructor(
    private val ids: LongArray,
    private val slots: IntArray,
    val size: Int,
) {
    // The Rust index appends first footer, first banner and unambiguous to the hash slots.
    val unambiguous get() = slots.last() == 1
    private var selectionIds: Set<Long>? = null

    fun idsForSelection(rows: List<MessageListViewItem>): Set<Long> {
        selectionIds?.let { return it }
        // Keep the adapter's established HashMap key order for bulk actions and saved selection.
        val ordered = HashSet<Long>(rows.size)
        for (row in rows) if (row is MessageListItem) ordered.add(row.uniqueId)
        selectionIds = ordered
        return ordered
    }

    fun position(id: Long): Int {
        // Match the portable index's Long.hashCode spread and linear probe.
        val mask = slots.size - TRAILER - 1
        val hash = id.hashCode()
        var slot = (hash xor (hash ushr 16)) and mask
        while (true) {
            val entry = slots[slot]
            if (entry == 0) return -1
            val position = entry - 1
            if (ids[position] == id) return position
            slot = (slot + 1) and mask
        }
    }

    fun next(rows: List<MessageListViewItem>, previous: IntArray): InboxRowIndex {
        if (rows.isEmpty()) return EMPTY
        val nextIds = LongArray(rows.size)
        // Leave an empty slot for unsuccessful lookups and at least 25% spare capacity.
        var capacity = 2
        while (capacity - capacity / 4 <= rows.size) capacity = Math.multiplyExact(capacity, 2)
        val nextSlots = IntArray(capacity + TRAILER)
        for ((index, row) in rows.withIndex()) {
            nextIds[index] = row.viewId
            previous[index] = row.viewType
        }
        MailNativeLibrary.load()
        val distinct = publishV2(ids, slots, nextIds, nextSlots, previous)
        check(distinct >= 0)
        return InboxRowIndex(nextIds, nextSlots, distinct)
    }

    private external fun publishV2(
        oldIds: LongArray,
        oldSlots: IntArray,
        ids: LongArray,
        slots: IntArray,
        previous: IntArray,
    ): Int

    companion object {
        private const val TRAILER = 3
        val EMPTY = InboxRowIndex(longArrayOf(), intArrayOf(0, -1, -1, 1), 0)
    }
}
