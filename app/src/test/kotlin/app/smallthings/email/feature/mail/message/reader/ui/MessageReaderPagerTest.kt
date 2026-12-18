package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageReaderPagerTest {
    private val account = AccountIdFactory.create()
    private fun page(id: Long, uid: String = id.toString()) = MessageReaderPage(MessageReference(account, 12, uid), id)
    private fun mailbox(vararg pages: MessageReaderPage) = MessageReaderMailbox(pages.toList())

    @Test
    fun bothLookupChainsCheckExactKeysAndRetainTheirDuplicateOrder() {
        val a = page(0, "Aa")
        val b = page(0x100000001L, "BB")
        val last = page(-2, "Aa")
        val box = mailbox(a, b, last)
        assertEquals(a.reference.hashCode(), b.reference.hashCode())
        assertEquals(a.itemId.hashCode(), b.itemId.hashCode())
        assertEquals(0, box.firstPositionOf(a.reference))
        assertEquals(2, box.positionOf(a.reference))
        assertSame(last, box.page(a.reference))
        assertSame(b, box.page(b.reference))
        assertTrue(box.containsItem(0))
        assertTrue(box.containsItem(b.itemId))
        assertFalse(box.containsItem(0x200000002L))
        assertNull(box.page(b.reference.copy(folderId = 13)))
        assertFalse(MessageReaderMailbox.EMPTY.containsItem(0))
    }

    @Test
    fun compactSnapshotKeepsBothExactKeysAcrossReorderAndReplacement() {
        val first = page(Long.MIN_VALUE, "Aa")
        val collision = page(0x100000001L, "BB")
        val duplicate = page(-2L, "Aa")
        fun row(page: MessageReaderPage) = mock<MessageListItem>().also {
            whenever(it.messageReference).thenReturn(page.reference)
            whenever(it.uniqueId).thenReturn(page.itemId)
        }
        val expected = listOf(first, collision, duplicate)
        val compact = MessageReaderMailbox.fromRows(expected.map(::row))
        val materialized = MessageReaderMailbox(expected)
        assertTrue(compact.sameOrder(materialized.pages))
        assertEquals(0, compact.firstPositionOf(first.reference))
        assertEquals(2, compact.positionOf(first.reference))
        assertEquals(1, compact.positionOf(collision.reference))
        assertEquals(Long.MIN_VALUE, compact.itemIdAt(0))
        assertFalse(compact.containsItem(Long.MIN_VALUE + 1))
        assertNull(compact.referenceAtOrNull(-1))

        val retained = page(-3L, "retained")
        val reordered = readerPagesFor(retained.reference, retained, compact.pages, previousPosition = 1)
        assertSame(retained, reordered[1])
        assertEquals(listOf(first, retained, collision, duplicate), reordered)
        val replacementOwner = MessageReaderFragmentIds().apply { remember(page(0x100000001L, "prior UID")) }
        val fixed = MessageReaderMailbox(replacementOwner.resolve(reordered))
        assertEquals(-4L, fixed.page(collision.reference)?.itemId)
        assertEquals(0x100000001L, compact.page(collision.reference)?.itemId)
        assertEquals(1, fixed.positionOf(retained.reference))
        assertEquals(3, fixed.positionOf(first.reference))
    }

    @Test
    fun replacementIdsStayLocalToTheNewPublication() {
        val a = page(91, "old")
        val before = mailbox(a)
        val bindings = MessageReaderFragmentIds().apply { remember(a) }
        assertSame(before.pages, bindings.resolve(before.pages))
        val next = page(91, "new")
        val raw = mailbox(next)
        val after = MessageReaderMailbox(bindings.resolve(raw.pages))
        assertEquals(-2L, after.page(next.reference)?.itemId)
        assertFalse(after.containsItem(91))
        assertTrue(after.containsItem(-2))
        assertNull(after.page(a.reference))
        assertSame(a, before.page(a.reference))
        assertSame(next, raw.page(next.reference))
    }

    @Test
    fun confirmedLayoutReadSurvivesRowRefreshAndCancelsOnlyTheRetiredSource() = runTest {
        val row = MessageListItem(
            account = mock(), subject = null, threadCount = 1, messageDate = 0, internalDate = 0,
            displayName = "", displayAddress = null, previewText = "",
            isMessageEncrypted = false, isRead = false, isStarred = false, isAnswered = false, isForwarded = false,
            hasAttachments = false, uniqueId = 7, folderId = 12, messageUid = "17", databaseId = 73, threadRoot = 0,
            contactColor = 0, uidValidity = 3,
        )
        val refreshed = row.copy(isRead = true)
        val resume = CompletableDeferred<Unit>()
        var decoded = 0
        fun start() = launch { resume.await(); decoded++ }
        val selected = start()
        val retained = ConfirmedLayoutRead(row, 1, start())
        assertSame(retained, retained.retainFor(refreshed, 1))
        for ((replacement, generation) in listOf(
            null to 1L, refreshed to 2L, row.copy(databaseId = 74) to 1L, row.copy(uidValidity = 4) to 1L,
            row.copy(account = mock()) to 1L, row.copy(hasAttachments = true) to 1L,
        )) {
            val obsolete = ConfirmedLayoutRead(row, 1, start())
            runCurrent()
            assertNull(obsolete.retainFor(replacement, generation))
            assertTrue(obsolete.job.isCancelled)
        }
        resume.complete(Unit)
        runCurrent()
        assertTrue(selected.isCompleted && retained.job.isCompleted)
        assertEquals(2, decoded)
    }

    @Test
    fun selectedWhileNeighborLookupIsSuspendedDoesNotAcquireOrBindPassiveDocument() = runTest {
        val gate = CompletableDeferred<Unit>()
        val request = SwipeDocumentRequest(mock<MessageListItem>(), generation = 1)
        var loadingSelected = false
        var passiveBinds = 0
        var advisoryStarts = 0
        val expected = app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.NeighborDocument("target html", 9L)
        val lookup = launch {
            val document = loadCurrentSwipeDocument({ !loadingSelected }) {
                gate.await()
                expected
            }
            if (document != null) {
                passiveBinds++
            } else {
                request.onFailureIfCurrent(!loadingSelected) { advisoryStarts++ }
            }
        }
        runCurrent()
        loadingSelected = true
        gate.complete(Unit)
        lookup.join()
        assertEquals(0, passiveBinds)
        assertEquals(0, advisoryStarts)
        assertFalse(request.declined)
        assertEquals(expected, loadCurrentSwipeDocument({ true }) { expected })
    }

    @Test
    fun rejectedPassiveDocumentFallsBackToOneAdvisoryReadPerSwipeOwner() = runTest {
        val reference = page(1).reference
        val row = mock<MessageListItem>()
        val request = SwipeDocumentRequest(row, generation = 1)
        val source = ReaderPagePreparation.Source(reference, databaseId = 7, generation = 1)
        val advisoryStarts = mutableListOf<MessageReference>()
        val preparation = ReaderPagePreparation { selected ->
            advisoryStarts += selected.reference
            Job()
        }
        var passiveReads = 0
        suspend fun prepare(attempt: SwipeDocumentRequest) {
            if (attempt.declined) {
                preparation.prepare(source, swipeOwned = true)
                return
            }
            val document = loadCurrentSwipeDocument({ true }) {
                passiveReads++
                null
            }
            if (document == null) attempt.onFailureIfCurrent(true) { preparation.prepare(source, swipeOwned = true) }
        }

        prepare(request)
        assertTrue(request.declined)
        assertTrue(request.matches(row, generation = 1))
        assertFalse(request.matches(row, generation = 2))
        assertFalse(request.matches(mock<MessageListItem>(), generation = 1))
        prepare(request) // Further scroll and settle events see the same declined request.
        assertEquals(1, passiveReads)
        assertEquals(listOf(reference), advisoryStarts)

        preparation.retireSwipe(reference)
        assertFalse(preparation.owns(source))
        val laterSwipe = SwipeDocumentRequest(row, generation = 1)
        prepare(laterSwipe) // A fresh target ownership interval can be tried again.
        assertEquals(2, passiveReads)
        assertEquals(listOf(reference, reference), advisoryStarts)
        preparation.clear()
    }

    @Test
    fun passivePriorityPreservesSameSourceLookaheadThroughRejectionAndFastSettle() = runTest {
        val source = ReaderPagePreparation.Source(page(1).reference, databaseId = 7, generation = 1)
        for (rejectionBeforeSettle in listOf(true, false)) {
            val gate = CompletableDeferred<Unit>()
            val started = mutableListOf<ReaderPagePreparation.Source>()
            val prepared = mutableListOf<ReaderPagePreparation.Source>()
            val preparation = ReaderPagePreparation { requested ->
                started += requested
                launch {
                    gate.await()
                    prepared += requested
                }
            }

            preparation.prepare(source)
            runCurrent()
            preparation.prioritizeSwipeRenderer(source)
            assertTrue(preparation.owns(source))

            if (!rejectionBeforeSettle) preparation.keepOnly(source.reference)
            val passiveRequest = SwipeDocumentRequest(mock<MessageListItem>(), source.generation)
            passiveRequest.onFailureIfCurrent(rejectionBeforeSettle) { preparation.prepare(source, swipeOwned = true) }
            if (rejectionBeforeSettle) preparation.keepOnly(source.reference)
            assertEquals(listOf(source), started)

            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(source), prepared)

            preparation.prioritizeSwipeRenderer(source)
            preparation.prepare(source, swipeOwned = true)
            assertEquals(listOf(source), started)
        }
    }

    @Test
    fun cancelledSwipeCannotPublishAndTheSameTargetCanBeAdmittedAgain() = runTest {
        val source = ReaderPagePreparation.Source(page(1).reference, databaseId = 7, generation = 1)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val gates = ArrayDeque(listOf(firstGate, secondGate))
        val published = mutableListOf<ReaderPagePreparation.Source>()
        val preparation = ReaderPagePreparation { request ->
            launch {
                gates.removeFirst().await()
                published += request
            }
        }

        preparation.prepare(source, swipeOwned = true)
        runCurrent()
        preparation.prioritizeSwipeRenderer(source)
        assertTrue(preparation.owns(source))
        preparation.retireSwipe(source.reference)
        firstGate.complete(Unit)
        runCurrent()
        assertFalse(preparation.owns(source))
        assertTrue(published.isEmpty())

        preparation.prepare(source, swipeOwned = true)
        runCurrent()
        secondGate.complete(Unit)
        runCurrent()
        assertEquals(listOf(source), published)
    }

    @Test
    fun sameSourceRetryCannotAuthorizeTheOldLeaseOrOutliveSynchronousRetirement() {
        val source = ReaderPagePreparation.Source(page(1).reference, 7, 1)
        val leases = mutableListOf<ReaderPagePreparation.Source>()
        val jobs = mutableListOf<Job>()
        lateinit var owner: ReaderPagePreparation
        owner = ReaderPagePreparation { lease ->
            leases += lease
            assertTrue(owner.ownsLease(lease))
            if (leases.size == 2) owner.clear()
            Job().also(jobs::add)
        }
        repeat(3) { owner.prepare(source, swipeOwned = true); if (it == 0) owner.retireSwipe(source.reference) }
        assertTrue(jobs[0].isCancelled && jobs[1].isCancelled)
        assertFalse(owner.ownsLease(leases.first()))
        assertTrue(owner.ownsLease(leases.last()))
        assertTrue(owner.owns(source))
        owner.clear()
    }

    @Test
    fun aNewGenerationOrDatabaseRowReplacesSameReferenceAdvisoryWork() {
        val source = ReaderPagePreparation.Source(page(1).reference, databaseId = 7, generation = 1)
        val newerGeneration = source.copy(generation = 2)
        val newerRow = newerGeneration.copy(databaseId = 8)
        val jobs = mutableMapOf<ReaderPagePreparation.Source, Job>()
        val preparation = ReaderPagePreparation { requested -> Job().also { jobs[requested] = it } }

        preparation.prepare(source, swipeOwned = true)
        preparation.prepare(newerGeneration, swipeOwned = true)
        assertTrue(checkNotNull(jobs[source]).isCancelled)
        assertTrue(preparation.owns(newerGeneration))

        preparation.prioritizeSwipeRenderer(newerRow)
        assertTrue(checkNotNull(jobs[newerGeneration]).isCancelled)
        assertFalse(preparation.owns(newerGeneration))
        preparation.prepare(newerRow, swipeOwned = true)
        assertTrue(preparation.owns(newerRow))
        preparation.keepCurrentSource { null }
        assertTrue(checkNotNull(jobs[newerRow]).isCancelled)
        assertFalse(preparation.owns(newerRow))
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
        val started = mutableListOf<ReaderPagePreparation.Source>()
        val preparation = ReaderPagePreparation { source ->
            started += source
            Job().also { jobs += it }
        }
        val (forward, backward) = (1L..2L).map { ReaderPagePreparation.Source(page(it).reference, it, 1) }

        // A press in the still-visible list can arrive before this reader's idle lookahead.
        preparation.prepare(forward, listOwnsDocument = true)
        assertTrue(started.isEmpty())
        assertEquals(false, preparation.owns(forward))
        preparation.prepare(forward)
        assertEquals(true, preparation.owns(forward))
        val otherAccount = MessageReference(AccountIdFactory.create(), forward.reference.folderId, forward.reference.uid)
        assertFalse(preparation.owns(forward.copy(reference = otherAccount)))
        preparation.prepare(forward, swipeOwned = true)
        preparation.retireSwipe(forward.reference)
        assertTrue(jobs.last().isActive) // Independent lookahead survives cancellation of the coincident swipe.
        assertEquals(listOf(forward), started)
        preparation.prepare(backward, swipeOwned = true)
        assertEquals(true, jobs.first().isCancelled)
        preparation.keepOnly(backward.reference)
        preparation.retireSwipe(backward.reference)
        assertEquals(true, jobs.last().isActive)
        preparation.keepOnly(forward.reference)
        assertEquals(true, jobs.last().isCancelled)
        assertEquals(listOf(forward, backward), started)
    }

    @Test
    fun losingReaderOwnershipCancelsBothAdjacentReads() {
        val jobs = mutableListOf<Job>()
        val preparation = ReaderPagePreparation { Job().also(jobs::add) }
        val sources = listOf(2L, 1L).map { ReaderPagePreparation.Source(page(it).reference, it, 1) }
        preparation.prepareNeighbors(sources) { false }
        preparation.prepareNeighbors(sources) { false }
        assertEquals(2, jobs.size)
        preparation.clear()
        assertTrue(jobs.all { it.isCancelled })
        assertTrue(sources.none(preparation::owns))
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

    @Test
    fun aSynchronousMountCanPublishANewSourceAndCloseCannotReopen() = runTest {
        val a = page(1)
        val b = page(2)
        val initial = mailbox(a)
        val newer = mailbox(b, a)
        val worker = Worker()
        val commits = mutableListOf<Int>()
        lateinit var pager: MessageReaderPager
        pager = MessageReaderPager(this, MessageReaderFragmentIds(), a.reference, null, worker) { _, index, _ ->
            commits += index
            if (commits.size == 1) pager.submit(newer)
        }
        pager.submit(initial)
        runCurrent()
        assertFalse(pager.hasApplied(initial))
        worker.runNext()
        runCurrent()
        assertTrue(pager.hasApplied(newer))
        assertEquals(listOf(0, 1), commits)
        pager.close()
        pager.submit(initial)
        pager.setScrolling(false)
        runCurrent()
        assertFalse(pager.hasApplied(initial))
        assertTrue(worker.tasks.isEmpty())
        assertEquals(2, commits.size)
    }

    private class Worker : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext() = tasks.removeFirst().run()
    }
}
