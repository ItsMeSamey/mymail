package app.smallthings.email.legacy.ui.messageview

import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.core.text.HtmlCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.export.MessageExportError
import app.smallthings.email.feature.mail.message.export.MessageExportResult
import app.smallthings.email.feature.mail.message.export.MessageExporter
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem.Kind
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.ManualBodyWorker
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.allowsPictures
import app.smallthings.email.legacy.view.submission
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.eygraber.uri.Uri
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmedMessageExportTest {
    @Test
    fun admittedExportsFinishAndReportFailuresAfterReaderCloses() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (fails in listOf(false, true)) {
                val release = CompletableDeferred<Unit>()
                val written = StringBuilder()
                val source = Uri.parse("content://source/message")
                val destination = Uri.parse("content://destination/document")
                val exporter = object : MessageExporter {
                    override suspend fun export(sourceUri: Uri, destinationUri: Uri): MessageExportResult {
                        assertEquals(source, sourceUri)
                        assertEquals(destination, destinationUri)
                        written.append("header")
                        release.await()
                        if (fails) return Outcome.failure(MessageExportError.Io())
                        written.append("body")
                        return Outcome.success(Unit)
                    }
                }
                val owner = ConfirmedMessageExport(backgroundScope, exporter)
                var failures = 0
                val reader = launch {
                    owner.start(source, destination) { failures++ }
                    awaitCancellation()
                }
                runCurrent()
                assertEquals("header", written.toString())
                reader.cancelAndJoin()
                release.complete(Unit)
                runCurrent()
                assertEquals(if (fails) "header" else "headerbody", written.toString())
                assertEquals(if (fails) 1 else 0, failures)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}

class LastSelectedFolderStoreTest {
    private val testSubject = LastSelectedFolderStore()

    @Test
    fun `get should return null when no folder was chosen`() {
        assertThat(testSubject.get(AccountIdFactory.create())).isNull()
    }

    @Test
    fun `get should return the folder last chosen for each account`() {
        // Arrange
        val accountId = AccountIdFactory.create()
        val otherAccountId = AccountIdFactory.create()

        // Act
        testSubject.set(accountId, FIRST_FOLDER_ID)
        testSubject.set(accountId, SECOND_FOLDER_ID)
        testSubject.set(otherAccountId, FIRST_FOLDER_ID)

        // Assert
        assertThat(testSubject.get(accountId)).isEqualTo(SECOND_FOLDER_ID)
        assertThat(testSubject.get(otherAccountId)).isEqualTo(FIRST_FOLDER_ID)
    }

    private companion object {
        const val FIRST_FOLDER_ID = 1L
        const val SECOND_FOLDER_ID = 2L
    }
}

@Config(sdk = [28])
class McpReaderFormatOwnerTest : LegacyUiRobolectricTest() {
    @Test
    fun formatUsesTheLocalReaderAndItsNormalPlainExtraction() {
        val reader = Fixture()
        val revision = reader.revision()
        assertEquals("format_requested", reader.select(revision, McpReaderFormat.PLAIN))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.PLAIN))
        verify(reader.loader).setIncludePlainText(true)
        assertEquals("format_requested", reader.select(revision, McpReaderFormat.HTML))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.HTML))
    }

    @Test
    fun wrongIdentityLoadingAndRetirementRejectTheSelection() {
        val reader = Fixture()
        val revision = reader.revision()
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference.copy(folderId = 10), 21, 31))
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 22, 31))
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 21, 32))
        whenever(reader.message.isSet(Flag.DELETED)).thenReturn(true)
        assertEquals("reader_target_changed", reader.rejection(revision))
        whenever(reader.message.isSet(Flag.DELETED)).thenReturn(false)
        reader.setBodyPresented(false)
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 21, 31))
        assertEquals("reader_target_changed", reader.rejection(revision))
        reader.setBodyPresented(true)

        // The parent can retire the selected frame without pausing the Fragment.
        reader.fragment.pauseSelectedFrame()
        val selectedAgain = reader.revision()
        assertNotEquals(revision, selectedAgain)
        assertEquals("reader_target_changed", reader.rejection(revision))

        // Activity pause also invalidates pending requests for the same message and view.
        reader.fragment.onPause()
        assertNotEquals(selectedAgain, reader.revision())
        assertEquals("reader_target_changed", reader.rejection(selectedAgain))
        verify(reader.loader, never()).setIncludePlainText(any())
    }

    @Test
    fun unavailablePartFailsWithoutChangingTheReadableMode() {
        val reader = Fixture()
        whenever(reader.loader.isReaderSourceUnavailableFor(reader.message)).thenReturn(true)
        val revision = reader.revision()
        assertEquals("reader_format_unavailable", reader.rejection(revision))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.HTML))
        verify(reader.loader, never()).setIncludePlainText(any())
    }

    private class Fixture {
        private val account = UiFakeLegacyAccount.create()
        val reference = MessageReference(account.id, 9, "fixture")
        val fragment = MessageViewFragment()
        val message = mock<LocalMessage>()
        val top = mock<MessageTopView>()
        val loader = mock<MessageLoaderHelper>()

        init {
            val accounts = mock<LegacyAccountManager>()
            whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
            loadKoinModules(module { single<LegacyAccountManager> { accounts } })

            whenever(message.makeMessageReference()).thenReturn(reference)
            whenever(message.databaseId).thenReturn(21L)
            whenever(message.messagePartId).thenReturn(31L)
            val info = MessageViewInfo(
                message, true, null, null, false, "<p>Fixture</p>", null, emptyList(), null, null, null, emptyList(), null,
            )
            val root = mock<View>()
            whenever(root.isAttachedToWindow).thenReturn(true)
            whenever(root.isShown).thenReturn(true)
            whenever(root.hasWindowFocus()).thenReturn(true)
            whenever<() -> Boolean>(top.isSelectedReader).thenReturn { true }
            whenever(top.hasDisplayedMessageBody()).thenReturn(true)

            var renderPlain = false
            whenever(top.renderPlainFormat).thenAnswer { renderPlain }
            doAnswer {
                renderPlain = it.getArgument(0)
                null
            }.whenever(top).renderPlainFormat = any()
            ReflectionHelpers.setField(fragment, "mView", root)
            ReflectionHelpers.setField(fragment, "messageTopView", top)
            ReflectionHelpers.setField(fragment, "message", message)
            ReflectionHelpers.setField(fragment, "messageReference", reference)
            ReflectionHelpers.setField(fragment, "account", account)
            ReflectionHelpers.setField(fragment, "mMessageViewInfo", info)
            ReflectionHelpers.setField(fragment, "messageLoaderHelper", loader)
            setBodyPresented(true)
        }

        fun setBodyPresented(presented: Boolean) =
            ReflectionHelpers.setField(fragment, "bodyPresented", presented)

        fun revision(): String = checkNotNull(fragment.mcpReaderFormatRevision(reference, 21, 31))

        fun select(revision: String, format: McpReaderFormat): String =
            fragment.applyMcpReaderFormat(reference, 21, 31, revision, format)

        fun rejection(revision: String): String =
            (runCatching { select(revision, McpReaderFormat.PLAIN) }.exceptionOrNull() as McpAppNavigationException).code
    }
}

class MessagePrinterTest : RobolectricTest() {
    @Test
    fun printDocumentInstallsImagePolicyBeforeBodyUnlessReaderAdmittedRemoteImages() {
        val printer = MessagePrinter(ApplicationProvider.getApplicationContext(), "Email", "No subject")
        val body = "<p>Printed content</p>"
        val blocked = printer.buildFullHtml("", body, allowRemoteImages = false)
        val allowed = printer.buildFullHtml("", body, allowRemoteImages = true)
        val policy = "img-src cid: data:"
        assertTrue(blocked.indexOf(policy) in 0 until blocked.indexOf("<body>"))
        assertTrue(!allowed.contains(policy))
        assertTrue(blocked.contains(body) && allowed.contains(body))
    }

    @Test
    fun printedHeadersKeepLiteralNamesAndSubjects() {
        val message = MimeMessage().apply {
            setSubject("Plan &amp; <Phase>")
            setHeader("From", "\"Team <North>\" <north@example.invalid>")
            setHeader("To", "\"Sales &amp; Support\" <sales@example.invalid>")
        }
        val printer = MessagePrinter(ApplicationProvider.getApplicationContext(), "Email", "No subject")
        val printed = HtmlCompat.fromHtml(printer.buildHeaderHtml(message), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

        assertTrue(printed.contains("Plan &amp; <Phase>"))
        assertTrue(printed.contains("Team <North> <north@example.invalid>"))
        assertTrue(printed.contains("Sales &amp; Support <sales@example.invalid>"))
    }
}

class MessageReaderPageTest {
    private val accountId = AccountIdFactory.of("6b84207b-25de-4dab-97c3-953bbf03fec6")
    private val selected = MessageReference(accountId, 1, "selected")
    private val neighbor = MessageReaderPage(MessageReference(accountId, 1, "neighbor"), 42)

    @Test
    fun opensRequestedMessageEvenBeforeMailboxLoads() {
        val result = readerPagesFor(selected, previousPage = null, mailboxPages = emptyList())

        assertThat(result).isEqualTo(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)))
    }

    @Test
    fun keepsSelectedMessageOpenAfterItLeavesAnUnreadFilter() {
        val selectedPage = MessageReaderPage(selected, 43)
        val next = MessageReaderPage(selected.copy(uid = "next"), 44)
        val result = readerPagesFor(selected, selectedPage, listOf(neighbor, next), previousPosition = 1)

        assertThat(result).isEqualTo(listOf(neighbor, selectedPage, next))
    }

    @Test
    fun shrinkingMailboxClampsFormerPositionAndKeepsReaderIdsUniqueAfterUidRemap() {
        val selectedPage = MessageReaderPage(selected, 43)
        val remapped = selectedPage.copy(reference = selected.copy(uid = "remapped"))
        val result = readerPagesFor(selected, selectedPage, listOf(neighbor, remapped), previousPosition = 4)

        assertThat(result).isEqualTo(listOf(neighbor, selectedPage))
    }

    @Test
    fun swipingAfterUidRemapDoesNotReuseThePreviousMessageFragment() {
        val old = MessageReaderPage(selected, 43)
        val remapped = old.copy(reference = selected.copy(uid = "server-uid"))
        val mailbox = listOf(remapped, neighbor)
        val ids = MessageReaderFragmentIds().apply { remember(old) }

        val whileOpen = ids.resolve(readerPagesFor(selected, old, mailbox, previousPosition = 0))
        assertThat(whileOpen).isEqualTo(listOf(old, neighbor))

        val afterSwipe = ids.resolve(readerPagesFor(neighbor.reference, neighbor, mailbox, previousPosition = 1))
        assertThat(afterSwipe.map { it.reference }).isEqualTo(listOf(remapped.reference, neighbor.reference))
        assertThat(afterSwipe.first().itemId).isNotEqualTo(old.itemId)
        assertThat(afterSwipe.last()).isEqualTo(neighbor)
        assertThat(ids.resolve(mailbox)).isEqualTo(afterSwipe)
    }

    @Test
    fun sameFolderAndUidInAnotherAccountCannotReplaceTheRequestedMessage() {
        val otherAccountId = AccountIdFactory.of("dd45e029-9858-4f43-9228-cef9d6a7d24f")
        val otherPage = MessageReaderPage(selected.copy(accountId = otherAccountId), 44)
        val result = readerPagesFor(selected, previousPage = otherPage, mailboxPages = listOf(otherPage))

        assertThat(result).isEqualTo(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)))
    }

    @Test
    fun keepsDirectPagerIdentityWhenMailboxArrivesWithNeighbors() {
        val standalone = MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)
        val result = readerPagesFor(
            reference = selected,
            previousPage = standalone,
            mailboxPages = listOf(neighbor, MessageReaderPage(selected, 43)),
        )

        assertThat(result).isEqualTo(listOf(neighbor, standalone))
    }
}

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

class ReaderAttachmentPolicyTest : RobolectricTest() {
    @Test
    fun everyCardSourceAndSheetCombination() {
        for (index in 0..15) {
            val unavailable = index and 1 != 0
            val image = index and 2 != 0
            val downloaded = index and 4 != 0
            val inline = index and 8 != 0
            val source = NativeMessageCapability.card(unavailable, image, downloaded, inline)
            val kind = when {
                unavailable -> Kind.Unavailable
                image && downloaded -> Kind.Image
                image && inline -> Kind.InlineImage
                inline -> Kind.InlineFile
                else -> Kind.File
            }
            assertEquals(kind, Kind.entries[source])

            val hasUri = image
            val locked = downloaded
            val sheet = NativeMessageCapability.sheetRow(unavailable, hasUri, locked, inline)
            assertEquals(!unavailable && hasUri, sheet.canAct)
            assertEquals(!unavailable && hasUri && locked, sheet.unlock)
            assertEquals(!unavailable && hasUri && !locked && !inline, sheet.directory)
            val card = NativeMessageCapability.cardRow(unavailable, locked)
            assertEquals(!unavailable, card.canAct)
            assertEquals(!unavailable && locked, card.unlock)
            assertEquals(false, card.directory)
        }
    }

    @Test
    fun rawExportDoesNotWaitForMetadataAndBulkNeverAcquiresANewSelection() {
        for (index in 0..7) {
            val failed = index and 1 != 0
            val manifest = index and 2 != 0
            val ready = index and 4 != 0
            fun resolve(kind: Int) = NativeMessageCapability.picker(kind, failed, manifest, ready)
            assertEquals(2, resolve(0))
            assertEquals(if (failed) 0 else if (!ready) 1 else 3, resolve(1))
            assertEquals(if (failed || !manifest) 0 else if (!ready) 1 else 4, resolve(2))
        }
    }
}

@Config(shadows = [ManualBodyWorker::class])
class ReaderColorChoicesTest : RobolectricTest() {
    @Test fun savedChoiceFollowsTheSameAccountFolderAndUidThroughRecreationAndPassivePreparation() {
        val first = MessageReference(AccountIdFactory.create(), 9L, "shared-uid")
        val siblings = listOf(first.copy(accountId = AccountIdFactory.create()), first.copy(folderId = 10L),
            first.copy(uid = "another-uid"))
        val state = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { owner ->
            val choices = ViewModelProvider(owner.get())[ReaderColorChoices::class.java]
            assertThat(choices.usesOriginal(first)).isFalse()
            choices.setOriginal(first, true)
            owner.pause().saveInstanceState(state)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).create(state).start().resume().use { owner ->
            val choices = ViewModelProvider(owner.get())[ReaderColorChoices::class.java]
            assertThat(choices.usesOriginal(first)).isTrue()
            for (sibling in siblings) assertThat(choices.usesOriginal(sibling)).isFalse()
            val config = mock<WebViewConfigProvider>()
            whenever(config.current()).thenReturn(WebViewConfig(true, true, 100))
            val renderer = NativeMessageBodyView(owner.get())
            val slot = FrameLayout(owner.get())
            val pool = mock<ReaderBodyPool>()
            for (reference in listOf(first, siblings.last())) {
                val passive = SwipeDocumentPresentation(pool, renderer, slot, choices.usesOriginal(reference))
                passive.bind("<p>Paper and ink</p>", config, 320) { true }
                val recipe = ReflectionHelpers.getField<NativeReaderProjection>(renderer, "readerProjection")
                assertThat(recipe.originalColors).isEqualTo(reference == first)
                assertThat(checkNotNull(renderer.submission()).html).isEqualTo("<p>Paper and ink</p>")
                assertThat(ReflectionHelpers.getField<Any?>(renderer, "imageResolver")).isNull()
                assertThat(renderer.childCount).isEqualTo(0)
                assertThat(renderer.allowsPictures).isFalse()
                passive.release()
            }
            choices.setOriginal(first, false)
            assertThat(choices.usesOriginal(first)).isFalse()
        }
    }
}

class ReaderHeaderLayoutTest {
    @Test
    fun countKeepsPriorityAndMirrorsInTightRows() {
        for (width in 0..32) {
            for (count in 0..width) {
                val slot = ReaderHeaderLayout.nameSlot(width, count, 8)
                if (width > count) assertTrue(slot.width > 0)
                for (name in 0..slot.width) {
                    val ltr = ReaderHeaderLayout.positions(width, name, count, slot.gap, rtl = false)
                    val rtl = ReaderHeaderLayout.positions(width, name, count, slot.gap, rtl = true)
                    assertEquals(width - name, rtl.nameLeft)
                    assertEquals(width - ltr.countLeft - count, rtl.countLeft)
                    assertTrue(rtl.countLeft >= 0)
                    if (name == 0) assertEquals(0, ltr.countLeft)
                }
            }
        }
    }

    @Test
    fun inlineDateAccountsForCryptoAndRoundedTextReserve() {
        assertFalse(ReaderHeaderLayout.inlineDate(229, 70, -1, 12f, 1f))
        assertTrue(ReaderHeaderLayout.inlineDate(230, 70, -1, 12f, 1f))
        assertFalse(ReaderHeaderLayout.inlineDate(288, 70, 24, 18.8f, 1f))
        assertTrue(ReaderHeaderLayout.inlineDate(289, 70, 24, 18.8f, 1f))
        assertFalse(ReaderHeaderLayout.inlineDate(500, -1, -1, 12f, 1f))
    }
}
