package app.smallthings.email.legacy.ui.messageview

import androidx.recyclerview.widget.DiffUtil
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Immutable order, selection lookup and FragmentStateAdapter membership for one published mailbox. */
internal class MessageReaderMailbox(val pages: List<MessageReaderPage>) {
    private val positions = HashMap<MessageReference, Int>(pages.size)
    private val itemIds = HashSet<Long>(pages.size)

    init {
        pages.forEachIndexed { index, page ->
            positions[page.reference] = index
            itemIds.add(page.itemId)
        }
    }

    fun positionOf(reference: MessageReference): Int = positions[reference] ?: -1

    fun page(reference: MessageReference): MessageReaderPage? = pages.getOrNull(positionOf(reference))

    fun containsItem(id: Long): Boolean = id in itemIds

    companion object {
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
    private var generation = 0L
    private var scrolling = false
    private var closed = false

    fun hasApplied(mailbox: MessageReaderMailbox): Boolean = !closed && requested === mailbox && applied === mailbox

    fun submit(mailbox: MessageReaderMailbox) {
        if (requested === mailbox) return
        requested = mailbox
        reconcile()
    }

    fun select(reference: MessageReference) {
        if (selected == reference) return
        selected = reference
        // A selected message retained outside an unread filter may now leave the pager.
        if (current !== applied) applied = null
        reconcile()
    }

    fun setScrolling(value: Boolean) {
        if (scrolling == value) return
        scrolling = value
        reconcile()
    }

    fun close() {
        closed = true
        pending?.cancel()
    }

    private fun reconcile() {
        val ticket = ++generation
        pending?.cancel()
        val mailbox = requested ?: return
        if (closed || scrolling || applied === mailbox) return

        val reference = selected
        if (current === MessageReaderMailbox.EMPTY && restoredPage == null && fragmentIds.revision == 0L) {
            val initial = if (mailbox.positionOf(reference) >= 0) mailbox else {
                MessageReaderMailbox(listOf(MessageReaderPage(reference, STANDALONE_MESSAGE_PAGE_ID)))
            }
            publish(mailbox, initial, reference, null)
            return
        }

        val before = current
        val position = before.positionOf(reference)
        val retained = before.pages.getOrNull(position) ?: restoredPage
        val ids = fragmentIds.copyForUpdate()
        val revision = ids.revision
        pending = scope.launch {
            val (next, diff) = withContext(worker) {
                // A flag-only refresh preserves the exact pager order and IDs.
                if (position >= 0 && before.pages == mailbox.pages) return@withContext before to null

                val selectedPages = readerPagesFor(
                    reference, retained, mailbox.pages,
                    previousPosition = position.takeIf { it >= 0 && before.pages.size > 1 },
                )
                val pages = ids.resolve(selectedPages)
                ensureActive()
                if (before.pages == pages) return@withContext before to null

                val next = if (mailbox.pages == pages) mailbox else MessageReaderMailbox(pages)
                val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = before.pages.size
                    override fun getNewListSize() = next.pages.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        ensureActive()
                        return before.pages[oldItemPosition].itemId == next.pages[newItemPosition].itemId
                    }
                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                        before.pages[oldItemPosition] == next.pages[newItemPosition]
                })
                next to diff
            }
            // The worker owns its ID copy. A neighbor fragment instantiated during the calculation
            // may have acquired an ID that the update would give to a different reference.
            if (closed || ticket != generation) return@launch
            if (fragmentIds.revision != revision) {
                reconcile()
            } else {
                if (ids.revision != revision) fragmentIds.adopt(ids)
                publish(mailbox, next, reference, diff)
            }
        }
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
