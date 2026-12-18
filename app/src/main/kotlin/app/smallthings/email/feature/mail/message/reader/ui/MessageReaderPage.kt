package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem

// Mailbox IDs combine account bits with a positive database ID. Reserve zero for a direct reader page.
internal const val STANDALONE_MESSAGE_PAGE_ID = 0L

internal data class MessageReaderPage(val reference: MessageReference, val itemId: Long)

/** Immutable adapter slots. A published list retains keys and primitive IDs, not a second page object per row. */
internal abstract class ReaderPageSlots : AbstractList<MessageReaderPage>(), RandomAccess {
    abstract fun referenceAt(index: Int): MessageReference
    abstract fun idAt(index: Int): Long
    override fun get(index: Int) = MessageReaderPage(referenceAt(index), idAt(index))

    fun samePage(index: Int, other: ReaderPageSlots, otherIndex: Int): Boolean =
        idAt(index) == other.idAt(otherIndex) && referenceAt(index) == other.referenceAt(otherIndex)

    fun sameOrder(other: ReaderPageSlots): Boolean {
        if (this === other) return true
        if (size != other.size) return false
        for (i in indices) if (!samePage(i, other, i)) return false
        return true
    }

    fun reorder(order: IntArray, pinned: MessageReaderPage): ReaderPageSlots {
        val base = this
        return object : ReaderPageSlots() {
            override val size = order.size
            override fun referenceAt(index: Int): MessageReference {
                val source = order[index]
                return if (source == -1) pinned.reference else base.referenceAt(source)
            }
            override fun idAt(index: Int): Long {
                val source = order[index]
                return if (source == -1) pinned.itemId else base.idAt(source)
            }
            override fun get(index: Int): MessageReaderPage {
                val source = order[index]
                return if (source == -1) pinned else base[source]
            }
        }
    }

    fun withIds(ids: LongArray): ReaderPageSlots {
        val base = this
        return object : ReaderPageSlots() {
            override val size = ids.size
            override fun referenceAt(index: Int) = base.referenceAt(index)
            override fun idAt(index: Int) = ids[index]
        }
    }

    companion object {
        fun snapshot(rows: List<MessageListItem>): ReaderPageSlots {
            val ids = LongArray(rows.size)
            val iterator = rows.iterator()
            val refs = Array(rows.size) { index ->
                val row = iterator.next()
                ids[index] = row.uniqueId
                row.messageReference
            }
            return object : ReaderPageSlots() {
                override val size = ids.size
                override fun referenceAt(index: Int) = refs[index]
                override fun idAt(index: Int) = ids[index]
            }
        }

        fun of(pages: List<MessageReaderPage>): ReaderPageSlots = pages as? ReaderPageSlots ?: object : ReaderPageSlots() {
            override val size = pages.size
            override fun referenceAt(index: Int) = pages[index].reference
            override fun idAt(index: Int) = pages[index].itemId
            override fun get(index: Int) = pages[index]
        }
    }
}

/** An existing pager fragment always keeps the message reference in its creation arguments. */
internal class MessageReaderFragmentIds {
    private var owners = mutableMapOf<Long, MessageReference>()
    private var ids = mutableMapOf<MessageReference, Long>()
    private var nextReplacement = -2L // RecyclerView reserves -1.
    var revision = 0L
        private set

    // Copy only identities handed to FragmentStateAdapter or reserved after a UID remap.
    fun copyForUpdate() = MessageReaderFragmentIds().also { copy ->
        copy.owners.putAll(owners)
        copy.ids.putAll(ids)
        copy.nextReplacement = nextReplacement
        copy.revision = revision
    }

    fun adopt(update: MessageReaderFragmentIds) {
        owners = update.owners
        ids = update.ids
        nextReplacement = update.nextReplacement
        revision = update.revision
    }

    fun remember(page: MessageReaderPage) {
        if (ids[page.reference] == page.itemId) return
        revision++
        owners[page.itemId] = page.reference
        ids[page.reference] = page.itemId
    }

    fun resolve(pages: List<MessageReaderPage>): List<MessageReaderPage> {
        if (owners.isEmpty()) return pages
        val slots = ReaderPageSlots.of(pages)
        var edited: LongArray? = null
        for (index in slots.indices) {
            val reference = slots.referenceAt(index)
            val id = slots.idAt(index)
            val known = ids[reference]
            val replacement = when {
                known != null && known == id -> continue
                known != null -> known
                id !in owners -> continue
                else -> {
                    while (nextReplacement in owners || slots.indices.any { slots.idAt(it) == nextReplacement }) nextReplacement--
                    (nextReplacement--).also { remember(MessageReaderPage(reference, it)) }
                }
            }
            if (edited == null) edited = LongArray(slots.size) { slots.idAt(it) }
            edited[index] = replacement
        }
        return edited?.let(slots::withIds) ?: pages
    }
}

internal fun readerPagesFor(
    reference: MessageReference,
    previousPage: MessageReaderPage?,
    mailboxPages: List<MessageReaderPage>,
    previousPosition: Int? = null,
    position: Int = mailboxPages.indexOfFirst { it.reference == reference },
): List<MessageReaderPage> {
    val retainedPage = previousPage?.takeIf { it.reference == reference }
    val slots = ReaderPageSlots.of(mailboxPages)
    // The common, unchanged binding needs no per-page materialization.
    val samePage = retainedPage != null && position in slots.indices &&
        slots.idAt(position) == retainedPage.itemId && slots.referenceAt(position) == retainedPage.reference
    val collisions = if (retainedPage == null || samePage ||
        position < 0 && previousPosition == null && retainedPage.itemId == STANDALONE_MESSAGE_PAGE_ID) null
        else ByteArray(slots.size) { i ->
            ((if (slots.idAt(i) == retainedPage.itemId) 1 else 0) or
                (if (slots.referenceAt(i) == reference) 2 else 0)).toByte()
        }
    val order = ReaderPagerWire.pages(position, previousPosition ?: Int.MIN_VALUE,
        retainedPage?.itemId == STANDALONE_MESSAGE_PAGE_ID, collisions) ?: return mailboxPages
    val pinned = retainedPage ?: MessageReaderPage(reference, STANDALONE_MESSAGE_PAGE_ID)
    return slots.reorder(order, pinned)
}

internal data class ReaderLoadingHeader(val subject: String?, val correspondent: String)

/** The exact single-message row supplies both labels. No body or thread summary is exposed. */
internal fun MessageListInfo.loadingHeader(reference: MessageReference): ReaderLoadingHeader? {
    val row = messageListItems.getOrNull(readerMailbox.positionOf(reference)) ?: return null
    if (row.messageReference != reference || row.threadCount > 1) return null
    val correspondent = row.displayName.toString()
    if (row.subject.isNullOrEmpty() && correspondent.isBlank()) return null
    return ReaderLoadingHeader(row.subject, correspondent)
}

/** ViewPager2 supplies the lower of the two partially visible positions, independent of layout direction. */
internal fun readerDragTarget(selected: Int, lowerVisible: Int, last: Int = -1): Int? =
    ReaderPagerWire.target(selected, lowerVisible, last).takeIf { it >= 0 }
