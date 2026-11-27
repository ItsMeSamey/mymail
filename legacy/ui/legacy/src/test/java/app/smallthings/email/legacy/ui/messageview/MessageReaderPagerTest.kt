package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageReaderPagerTest {
    private val account = AccountIdFactory.create()
    private fun page(id: Long, uid: String = id.toString()) = MessageReaderPage(MessageReference(account, 12, uid), id)
    private fun mailbox(vararg pages: MessageReaderPage) = MessageReaderMailbox(pages.toList())

    @Test
    fun selectedWhileNeighborLookupIsSuspendedDoesNotAcquireOrBindPassiveDocument() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var loadingSelected = false
        var passiveBinds = 0
        val expected = app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.NeighborDocument("target html", 9L)
        val lookup = launch {
            val document = loadCurrentSwipeDocument({ !loadingSelected }) {
                gate.await()
                expected
            }
            if (document != null) passiveBinds++
        }
        runCurrent()
        loadingSelected = true
        gate.complete(Unit)
        lookup.join()
        assertEquals(0, passiveBinds)
        assertEquals(expected, loadCurrentSwipeDocument({ true }) { expected })
    }

    @Test
    fun dragLooksAheadOnlyToTheVisibleNeighborOfTheSelectedPage() {
        assertEquals(2, readerDragTarget(selected = 1, lowerVisible = 1))
        assertEquals(0, readerDragTarget(selected = 1, lowerVisible = 0))
        assertNull(readerDragTarget(selected = -1, lowerVisible = 0))
        assertNull(readerDragTarget(selected = 3, lowerVisible = 0))
        assertNull(readerDragTarget(selected = 0, lowerVisible = -1))
    }

    @Test
    fun loadingHeaderFollowsIdentityAcrossReorderAndDropsDepartedOrAggregateRows() {
        val a = page(11)
        val b = page(12)
        fun row(page: MessageReaderPage, name: String, subject: String? = null, count: Int = 1) = mock<MessageListItem>().also {
            whenever(it.messageReference).thenReturn(page.reference)
            whenever(it.uniqueId).thenReturn(page.itemId)
            whenever(it.threadCount).thenReturn(count)
            whenever(it.displayName).thenReturn(name)
            whenever(it.subject).thenReturn(subject)
        }
        fun info(vararg rows: MessageListItem) = MessageListInfo(rows.toList(), false, false, false, false)

        val alice = row(a, "Alice", "Old subject")
        val ben = row(b, "Ben", "New subject")
        val expected = ReaderLoadingHeader("New subject", "Ben")
        assertEquals(expected, info(alice, ben).loadingHeader(b.reference))
        assertEquals(expected, info(ben, alice).loadingHeader(b.reference))
        assertNull(info(alice).loadingHeader(b.reference))
        val sameUidOtherAccount = MessageReference(AccountIdFactory.create(), b.reference.folderId, b.reference.uid)
        assertNull(info(ben).loadingHeader(sameUidOtherAccount))
        assertNull(info(ben).loadingHeader(MessageReference(account, 13, b.reference.uid)))
        assertEquals(ReaderLoadingHeader("Subject without sender", ""),
            info(row(b, "", "Subject without sender")).loadingHeader(b.reference))
        assertEquals(ReaderLoadingHeader(null, "Ben"), info(row(b, "Ben")).loadingHeader(b.reference))
        assertNull(info(row(b, "District", "Aggregate subject", count = 3)).loadingHeader(b.reference))
        assertNull(info(row(b, " ")).loadingHeader(b.reference))
    }

    @Test
    fun settlingPageSharesLookaheadAndAReversedSwipeOnlyRetiresOptionalWork() {
        val jobs = mutableListOf<Job>()
        val started = mutableListOf<MessageReference>()
        val preparation = ReaderPagePreparation { reference ->
            started += reference
            Job().also { jobs += it }
        }
        val (forward, backward) = (1L..2L).map { page(it).reference }

        // A press in the still-visible list can arrive before this reader's idle lookahead.
        preparation.prepare(forward, listOwnsDocument = true)
        assertEquals(emptyList<MessageReference>(), started)
        assertEquals(false, preparation.owns(forward))
        preparation.prepare(forward)
        assertEquals(true, preparation.owns(forward))
        assertEquals(false, preparation.owns(MessageReference(AccountIdFactory.create(), forward.folderId, forward.uid)))
        preparation.prepare(forward)
        assertEquals(listOf(forward), started)
        preparation.prepare(backward)
        assertEquals(true, jobs.first().isCancelled)
        preparation.keepOnly(backward)
        assertEquals(true, jobs.last().isActive)
        preparation.keepOnly(forward)
        assertEquals(true, jobs.last().isCancelled)
        assertEquals(listOf(forward, backward), started)
    }

    @Test
    fun freshTapImmediatelyUsesThePublishedOrderWithTheSelectedRealIdAndBothNeighbors() = runTest {
        val rows = (1L..4096L).map { page(it) }
        val mailbox = MessageReaderMailbox(rows)
        val selected = rows[2013]
        val calls = mutableListOf<MessageReaderMailbox>()
        val worker = Worker()
        val pager = MessageReaderPager(this, MessageReaderFragmentIds(), selected.reference, null, worker) { pages, index, diff ->
            assertNull(diff)
            assertEquals(rows.subList(2012, 2015), pages.pages.subList(index - 1, index + 2))
            assertEquals(true, pages.containsItem(selected.itemId))
            calls += pages
        }

        pager.submit(mailbox)
        pager.submit(mailbox)

        assertSame(mailbox, calls.single())
        runCurrent()
        assertEquals(0, worker.tasks.size)
    }

    @Test
    fun newerMailboxAndSwipeSupersedeAnAlreadyCalculatedReorderWithoutLosingTheSelectedMessage() = runTest {
        val (a, b, c) = (1L..3L).map { page(it) }
        val source = mailbox(a, b, c)
        val remapped = page(b.itemId, "new-uid")
        val worker = Worker()
        val ids = MessageReaderFragmentIds()
        val commits = mutableListOf<Pair<List<MessageReaderPage>, MessageReaderPage>>()
        val pager = MessageReaderPager(this, ids, a.reference, null, worker) { pages, index, _ ->
            commits += pages.pages to pages.pages[index]
            ids.remember(pages.pages[index])
        }

        pager.submit(source)
        pager.submit(mailbox(c, a, b))
        runCurrent()
        worker.runNext() // Leave the calculated result in the UI queue.
        pager.setScrolling(true)
        pager.submit(mailbox(c, remapped, a))
        pager.select(b.reference)
        ids.remember(b) // The user swiped to the old fragment before the new ordering was published.
        runCurrent()
        assertEquals(listOf(source.pages to a), commits)

        pager.setScrolling(false)
        runCurrent()
        worker.runNext()
        runCurrent()
        assertEquals(listOf(c, b, a) to b, commits.last())
        assertEquals(2, commits.size)

        pager.select(c.reference)
        runCurrent()
        worker.runNext()
        runCurrent()
        val (afterSwipe, active) = commits.last()
        assertEquals(c, active)
        assertEquals(listOf(c.reference, remapped.reference, a.reference), afterSwipe.map { it.reference })
        assertNotEquals(b.itemId, afterSwipe[1].itemId)
    }

    @Test
    fun newFragmentOwnershipInvalidatesComputedIdsAndClosingTheOldViewDiscardsItsQueuedDiff() = runTest {
        val (a, b) = (1L..2L).map { page(it) }
        val replacement = page(b.itemId, "replacement")
        val worker = Worker()
        val ids = MessageReaderFragmentIds()
        val commits = mutableListOf<List<MessageReaderPage>>()
        val pager = MessageReaderPager(this, ids, a.reference, null, worker) { pages, _, _ -> commits += pages.pages }

        pager.submit(mailbox(a, b))
        pager.submit(mailbox(a, replacement))
        runCurrent()
        worker.runNext()
        ids.remember(b)
        runCurrent()
        assertEquals(listOf(listOf(a, b)), commits)
        worker.runNext()
        runCurrent()
        assertEquals(replacement.reference, commits.last()[1].reference)
        assertNotEquals(b.itemId, commits.last()[1].itemId)

        pager.submit(mailbox(b, a))
        runCurrent()
        worker.runNext()
        pager.close()
        runCurrent()
        assertEquals(2, commits.size)
    }

    @Test
    fun restoredDirectPageKeepsItsIdAsAnEmptyMailboxFills() = runTest {
        val saved = page(STANDALONE_MESSAGE_PAGE_ID, "direct")
        val incoming = page(90, "direct")
        val previous = page(7)
        val worker = Worker()
        val ids = MessageReaderFragmentIds().apply { remember(saved) }
        val commits = mutableListOf<Pair<List<MessageReaderPage>, Int>>()
        val pager = MessageReaderPager(this, ids, saved.reference, saved, worker) { pages, index, _ ->
            commits += pages.pages to index
        }

        pager.submit(MessageReaderMailbox.EMPTY)
        runCurrent()
        worker.runNext()
        runCurrent()
        pager.submit(mailbox(previous, incoming))
        runCurrent()
        worker.runNext()
        runCurrent()

        assertEquals(listOf(listOf(saved) to 0, listOf(previous, saved) to 1), commits)
    }

    private class Worker : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext() = tasks.removeFirst().run()
    }
}
