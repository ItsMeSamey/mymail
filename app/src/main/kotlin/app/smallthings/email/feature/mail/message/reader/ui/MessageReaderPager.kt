package app.smallthings.email.legacy.ui.messageview

import androidx.recyclerview.widget.DiffUtil
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Immutable order, selection lookup and FragmentStateAdapter membership for one published mailbox. */
internal class MessageReaderMailbox private constructor(private val slots: ReaderPageSlots) {
    constructor(pages: List<MessageReaderPage>) : this(ReaderPageSlots.of(pages))

    val pages: List<MessageReaderPage> get() = slots
    // Two interleaved chains plus two bucket heads per row. The table is
    // private to this immutable publication; fragments never hold native handles.
    private val index = IntArray(Math.multiplyExact(slots.size, 4))
    private external fun chain(words: IntArray): Boolean

    init {
        if (slots.isNotEmpty()) {
            for (i in slots.indices) {
                index[2 * i] = slots.referenceAt(i).hashCode()
                index[2 * i + 1] = slots.idAt(i).hashCode()
            }
            MailNativeLibrary.load()
            check(chain(index))
        }
    }

    // Hashes select a bucket only. Compare the complete reference or entire
    // signed 64-bit ID, including synthetic standalone and replacement IDs.
    private inline fun find(column: Int, hash: Int, first: Boolean, matches: (Int) -> Boolean): Int {
        val size = slots.size
        if (size == 0) return -1
        val bucket = ((hash xor (hash ushr 16)) and Int.MAX_VALUE) % size
        var i = index[(size + bucket) * 2 + column] - 1
        var found = -1
        while (i >= 0) {
            if (matches(i)) {
                if (!first) return i
                found = i
            }
            i = index[i * 2 + column] - 1
        }
        return found
    }

    fun positionOf(reference: MessageReference): Int = find(0, reference.hashCode(), false) { slots.referenceAt(it) == reference }

    fun firstPositionOf(reference: MessageReference): Int = find(0, reference.hashCode(), true) { slots.referenceAt(it) == reference }

    fun page(reference: MessageReference): MessageReaderPage? = slots.getOrNull(positionOf(reference))
    fun referenceAtOrNull(index: Int): MessageReference? = if (index in slots.indices) slots.referenceAt(index) else null
    fun itemIdAt(index: Int): Long = slots.idAt(index)
    fun samePage(index: Int, other: MessageReaderMailbox, otherIndex: Int): Boolean = slots.samePage(index, other.slots, otherIndex)
    fun sameOrder(other: List<MessageReaderPage>): Boolean = slots.sameOrder(ReaderPageSlots.of(other))

    fun containsItem(id: Long): Boolean = find(1, id.hashCode(), false) { slots.idAt(it) == id } >= 0

    companion object {
        fun fromRows(rows: List<MessageListItem>) = MessageReaderMailbox(ReaderPageSlots.snapshot(rows))
        val EMPTY = MessageReaderMailbox(emptyList())
    }
}

/** Owned by a single pager view. All methods and the commit callback run on the owning UI thread. */
internal class MessageReaderPager(
    private val scope: CoroutineScope,
    private val fragmentIds: MessageReaderFragmentIds,
    initialReference: MessageReference,
    private val restoredPage: MessageReaderPage?,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val commit: (MessageReaderMailbox, Int, DiffUtil.DiffResult?) -> Unit,
) {
    private var selected = initialReference
    private var current = MessageReaderMailbox.EMPTY
    private var requested: MessageReaderMailbox? = null
    private var applied: MessageReaderMailbox? = null
    private var pending: Job? = null
    private var owner = 0L

    fun hasApplied(mailbox: MessageReaderMailbox): Boolean = requested === mailbox && applied === mailbox

    fun submit(mailbox: MessageReaderMailbox) {
        if (requested === mailbox) return
        requested = mailbox
        dispatch(reduce(ReaderPagerWire.SUBMIT))
    }

    fun select(reference: MessageReference) {
        if (selected == reference) return
        selected = reference
        dispatch(reduce(ReaderPagerWire.SELECT))
    }

    fun setScrolling(value: Boolean) = dispatch(reduce(if (value) ReaderPagerWire.DRAG else ReaderPagerWire.IDLE))
    fun close() = dispatch(reduce(ReaderPagerWire.CLOSE))

    // Only equality and ownership facts cross JNI. Rust owns the generation,
    // scroll barrier, outstanding worker ticket and disposition of its result.
    private fun reduce(event: Int, ticket: Long = 0L, idsCurrent: Boolean = true): Int {
        val source = requested
        val fresh = current === MessageReaderMailbox.EMPTY && restoredPage == null && fragmentIds.revision == 0L
        owner = ReaderPagerWire.step(owner, event, ticket, idsCurrent, source != null,
            source === applied, current === applied, fresh, fresh && source != null && source.positionOf(selected) >= 0)
        if (owner and ReaderPagerWire.FORGET != 0L) applied = null
        return owner.toInt() and ReaderPagerWire.EFFECT
    }

    private fun dispatch(effect: Int) {
        if (effect == ReaderPagerWire.IGNORE) return
        val ticket = owner ushr 8
        val previous = pending
        pending = null
        previous?.cancel()
        if (ticket != (owner ushr 8)) return
        when (effect) {
            ReaderPagerWire.RELEASE -> { requested = null; current = MessageReaderMailbox.EMPTY }
            ReaderPagerWire.MOUNT -> checkNotNull(requested).let { publish(it, it, selected, null) }
            ReaderPagerWire.DIRECT -> publish(checkNotNull(requested),
                MessageReaderMailbox(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID))), selected, null)
            ReaderPagerWire.DIFF -> calculate(ticket, checkNotNull(requested), selected)
        }
    }

    private fun calculate(ticket: Long, mailbox: MessageReaderMailbox, reference: MessageReference) {
        val before = current
        val position = before.positionOf(reference)
        val retained = before.pages.getOrNull(position) ?: restoredPage
        val ids = fragmentIds.copyForUpdate()
        val revision = ids.revision
        // Install before starting: an immediate dispatcher may re-enter submit from commit.
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val (next, diff) = withContext(worker) {
                // A flag-only refresh preserves the exact pager order and IDs.
                if (position >= 0 && before.sameOrder(mailbox.pages)) return@withContext before to null

                val selectedPages = readerPagesFor(
                    reference, retained, mailbox.pages,
                    previousPosition = position.takeIf { it >= 0 && before.pages.size > 1 },
                    position = mailbox.firstPositionOf(reference),
                )
                val pages = ids.resolve(selectedPages)
                ensureActive()
                if (before.sameOrder(pages)) return@withContext before to null

                val next = if (mailbox.sameOrder(pages)) mailbox else MessageReaderMailbox(pages)
                val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = before.pages.size
                    override fun getNewListSize() = next.pages.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        ensureActive()
                        return before.itemIdAt(oldItemPosition) == next.itemIdAt(newItemPosition)
                    }
                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                        before.samePage(oldItemPosition, next, newItemPosition)
                })
                next to diff
            }
            // The worker owns its ID copy. A neighbor fragment instantiated during the calculation
            // may have acquired an ID that the update would give to a different reference.
            val effect = reduce(ReaderPagerWire.RESULT, ticket, fragmentIds.revision == revision)
            if (effect == ReaderPagerWire.COMMIT) {
                pending = null
                if (ids.revision != revision) fragmentIds.adopt(ids)
                publish(mailbox, next, reference, diff)
            } else dispatch(effect)
        }
        pending = task
        task.start()
    }

    private fun publish(
        source: MessageReaderMailbox,
        next: MessageReaderMailbox,
        reference: MessageReference,
        diff: DiffUtil.DiffResult?,
    ) {
        applied = source
        if (current === next) return
        current = next
        commit(next, next.positionOf(reference), diff)
    }
}
