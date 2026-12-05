package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary

/** Immutable row positions keyed by exact message ID. Banner and footer rows have separate identities. */
internal class InboxRowIndex private constructor(
    private val ids: LongArray,
    private val slots: IntArray,
    val size: Int,
    private val banner: Int,
    private val footer: Int,
    val unambiguous: Boolean,
) {
    private var selectionIds: Set<Long>? = null

    fun idsForSelection(rows: List<MessageListViewItem>): Set<Long> {
        selectionIds?.let { return it }
        // Keep the adapter's established HashMap key order for bulk actions and saved selection.
        val ordered = HashSet<Long>(rows.size)
        for (row in rows) if (row is MessageListViewItem.Message) ordered.add(row.item.uniqueId)
        selectionIds = ordered
        return ordered
    }

    fun position(id: Long): Int {
        // Match the portable index's Long.hashCode spread and linear probe.
        val mask = slots.size - 1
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
        val nextSlots = IntArray(capacity)
        var count = 0
        var nextBanner = -1
        var nextFooter = -1
        var uniqueKinds = true
        for ((index, row) in rows.withIndex()) {
            when (row) {
                is MessageListViewItem.Message -> {
                    nextIds[index] = row.item.uniqueId
                    previous[index] = Int.MIN_VALUE
                    count++
                }
                MessageListViewItem.InAppNotificationBannerList -> {
                    previous[index] = banner
                    if (nextBanner < 0) nextBanner = index else uniqueKinds = false
                }
                is MessageListViewItem.Footer -> {
                    previous[index] = footer
                    if (nextFooter < 0) nextFooter = index else uniqueKinds = false
                }
            }
        }
        val distinct = if (count == 0) 0 else {
            MailNativeLibrary.load()
            build(ids, slots, nextIds, nextSlots, previous).also { check(it >= 0) }
        }
        return InboxRowIndex(nextIds, nextSlots, distinct, nextBanner, nextFooter, distinct == count && uniqueKinds)
    }

    private external fun build(
        oldIds: LongArray,
        oldSlots: IntArray,
        ids: LongArray,
        slots: IntArray,
        previous: IntArray,
    ): Int

    companion object {
        val EMPTY = InboxRowIndex(longArrayOf(), intArrayOf(0), 0, -1, -1, true)
    }
}
