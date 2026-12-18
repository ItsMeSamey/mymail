package app.smallthings.email.legacy.activity

import android.database.sqlite.SQLiteFullException
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.loader.app.LoaderManager
import androidx.loader.app.LoaderManager.LoaderCallbacks
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.ui.message.LocalMessageExtractorLoader
import app.smallthings.email.legacy.ui.message.LocalMessageLoader
import app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.Mockito.clearInvocations
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MessageLoaderHelperDraftTest : LegacyUiRobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private val reference = MessageReference(accountId, 7L, "draft-11656")
    private val account = mock<LegacyAccount>()
    private val accounts = mock<LegacyAccountManager>()
    private val controller = mock<MessagingController>()
    private val callbacks = mock<MessageLoaderHelper.MessageLoaderCallbacks>()
    private val loaders = mock<LoaderManager>()
    private val extractor = mock<MessageViewInfoExtractor>()
    private lateinit var helper: MessageLoaderHelper
    private lateinit var localCallbacks: LoaderCallbacks<LocalMessage?>
    private lateinit var decodeCallbacks: LoaderCallbacks<MessageViewInfo>
    private var decoderStarts = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        loadKoinModules(module { single<MessagingController> { controller } })
        whenever(account.id).thenReturn(accountId)
        whenever(accounts.findById(accountId)).thenReturn(account)
        doAnswer { invocation ->
            val id = invocation.getArgument<Int>(0)
            if (id == 1) {
                localCallbacks = invocation.getArgument(2)
            } else if (id == 2) {
                decoderStarts++
                decodeCallbacks = invocation.getArgument(2)
            }
            Loader<Any>(context).apply { registerListener(id) { _, _ -> } }
        }.whenever(loaders).restartLoader<Any>(any(), isNull<Bundle>(), any())
        helper = MessageLoaderHelper(context, loaders, mock<FragmentManager>(), callbacks, extractor, accounts)
    }

    private fun LocalMessageLoader.receiptGeneration(message: LocalMessage): Long =
        readerReceiptFor(message, null).let { if (it == -1L) -1L else it ushr 1 }

    @Test
    fun selectedAndFreshRawReadsKeepTheirOwnPreQueryGeneration() {
        val cache = app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared
        val before = cache.currentGeneration()
        val old = complete()
        val fresh = complete()
        val initial = app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead { old }
        cache.clear()
        whenever(controller.loadMessage(accountId, reference.folderId, reference.uid)).thenReturn(fresh)
        val loader = app.smallthings.email.legacy.ui.message.LocalMessageLoader(
            ApplicationProvider.getApplicationContext(), controller, accountId, reference, false, initial,
        )

        org.junit.Assert.assertSame(old, loader.loadInBackground())
        org.junit.Assert.assertEquals(before, loader.receiptGeneration(old))
        org.junit.Assert.assertSame(fresh, loader.loadInBackground())
        org.junit.Assert.assertEquals(cache.currentGeneration(), loader.receiptGeneration(fresh))
        org.junit.Assert.assertEquals(-1L, loader.receiptGeneration(old))
    }

    @Test
    fun coherentReceiptOnlyMarksExactTraceAndDoesNotCarryItAcrossFreshRead() {
        val cache = ReaderHtmlCache.shared
        val epoch = cache.currentGeneration()
        val selected = complete()
        val fresh = complete()
        val trace = ReaderOpenQaTrace.Trace(Any()) { _, _, _, _, _ -> }
        val wrongTrace = ReaderOpenQaTrace.Trace(Any()) { _, _, _, _, _ -> }
        val read = InitialRead(epoch, trace) { selected }
        val loader = LocalMessageLoader(ApplicationProvider.getApplicationContext(), controller, accountId,
            reference, false, read)
        assertSame(selected, loader.loadInBackground())
        assertEquals((epoch shl 1) or 1L, loader.readerReceiptFor(selected, trace))
        assertEquals(epoch shl 1, loader.readerReceiptFor(selected, wrongTrace))
        assertEquals(-1L, loader.readerReceiptFor(fresh, trace))
        cache.clear()
        whenever(controller.loadMessage(accountId, reference.folderId, reference.uid)).thenReturn(fresh)
        assertSame(fresh, loader.loadInBackground())
        assertEquals(-1L, loader.readerReceiptFor(selected, trace))
        assertEquals(cache.currentGeneration() shl 1, loader.readerReceiptFor(fresh, trace))
    }

    @Test
    fun completedSelectedReadBindsHeaderAndCreatesDecoderDuringLoaderActivation() {
        val owner = object : LifecycleOwner, ViewModelStoreOwner {
            override val lifecycle = LifecycleRegistry(this)
            override val viewModelStore = ViewModelStore()
        }
        owner.lifecycle.currentState = Lifecycle.State.STARTED
        val lifecycleLoaders = LoaderManager.getInstance(owner)
        val activeHelper = MessageLoaderHelper(
            ApplicationProvider.getApplicationContext(), lifecycleLoaders, mock<FragmentManager>(),
            callbacks, extractor, accounts,
        )
        val selected = complete()
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val read = InitialRead(generation) { selected }.apply { run() }
        doAnswer {
            assertNull(lifecycleLoaders.getLoader<MessageViewInfo>(2))
            activeHelper.setIncludePlainText(true)
            null
        }.whenever(callbacks).onMessageDataLoadFinished(same(selected))

        try {
            activeHelper.startSelectedReader(reference, account, read, null)

            val localLoader = lifecycleLoaders.getLoader<LocalMessage>(1) as LocalMessageLoader
            assertEquals(generation, localLoader.receiptGeneration(selected))
            val decoder = lifecycleLoaders.getLoader<MessageViewInfo>(2) as LocalMessageExtractorLoader
            assertTrue(decoder.isCreatedFor(selected, null, true))

            owner.lifecycle.currentState = Lifecycle.State.CREATED
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            assertSame(decoder, lifecycleLoaders.getLoader<MessageViewInfo>(2))
            verify(callbacks).onMessageDataLoadFinished(same(selected))
            verifyNoInteractions(controller)
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            owner.viewModelStore.clear()
        }
    }

    @Test
    fun detachingDuringSynchronousHeaderBindingDoesNotStartDecode() {
        val selected = complete()
        startLocalLoaderSynchronously()
        doAnswer {
            helper.onDestroy()
            null
        }.whenever(callbacks).onMessageDataLoadFinished(same(selected))

        helper.startSelectedReader(reference, account, InitialRead { selected }.apply { run() }, null)

        verify(callbacks).onMessageDataLoadFinished(same(selected))
        assertEquals(0, decoderStarts)
        verifyNoInteractions(controller)
    }

    @Test
    fun completedDeletedReadStillFailsBeforePublishingHeaderOrStartingDecode() {
        val selected = complete()
        whenever(selected.isSet(Flag.DELETED)).thenReturn(true)
        startLocalLoaderSynchronously()

        helper.startSelectedReader(reference, account, InitialRead { selected }.apply { run() }, null)

        verify(callbacks).onMessageDataLoadFailed()
        verify(callbacks, never()).onMessageDataLoadFinished(any())
        assertEquals(0, decoderStarts)
        verifyNoInteractions(controller)
    }

    @Test
    fun completedReadIsDeliveredImmediatelyAndInvalidationLoadsFreshStorage() {
        val selected = complete()
        val fresh = complete()
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val read = InitialRead(generation) { selected }.apply { run() }
        val loader = RecordingLocalMessageLoader(read)
        val delivered = mutableListOf<LocalMessage?>()
        loader.registerListener(1) { _, result ->
            delivered += result
            if (result === selected) assertEquals(generation, loader.receiptGeneration(selected))
        }

        loader.startLoading()

        assertEquals(listOf(selected), delivered)
        assertEquals(0, loader.loadRequests)
        verifyNoInteractions(controller)

        ReaderHtmlCache.shared.clear()
        whenever(controller.loadMessage(accountId, reference.folderId, reference.uid)).thenReturn(fresh)
        loader.onContentChanged()
        assertEquals(1, loader.loadRequests)
        loader.deliverResult(loader.loadInBackground())

        assertEquals(listOf(selected, fresh), delivered)
        assertEquals(-1L, loader.receiptGeneration(selected))
        assertEquals(ReaderHtmlCache.shared.currentGeneration(), loader.receiptGeneration(fresh))
        verify(controller).loadMessage(accountId, reference.folderId, reference.uid)
    }

    @Test
    fun cancelledSelectedReadExitsAsLoaderCancellation() {
        val read = InitialRead { throw java.util.concurrent.CancellationException() }
        val local = LocalMessageLoader(
            ApplicationProvider.getApplicationContext(), controller, accountId, reference, false, read, false, true,
        )
        assertThrows(androidx.core.os.OperationCanceledException::class.java) { local.loadInBackground() }
    }

    @Test
    fun incompleteReadRemainsOnWorkerPath() {
        val selected = complete()
        val read = InitialRead { selected }
        val loader = RecordingLocalMessageLoader(read)

        loader.startLoading()
        assertFalse(read.isDone)
        assertEquals(1, loader.loadRequests)
        assertSame(selected, loader.loadInBackground())
        verifyNoInteractions(controller)
    }

    @Test
    fun restartBeforeQueuedWorkerClaimsCompletedReadDoesNotDeliverTwice() {
        val selected = complete()
        val read = InitialRead { selected }
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val loader = LocalMessageLoader(context, controller, accountId, reference, false, read)
        val delivered = mutableListOf<LocalMessage?>()
        loader.registerListener(1) { _, result -> delivered += result }
        // Keep AsyncTaskLoader's real work pending until both starts have run.
        loader.setUpdateThrottle(SystemClock.uptimeMillis() + 30_000L)

        try {
            loader.startLoading()
            assertFalse(read.isDone)
            loader.stopLoading()
            read.run()
            loader.startLoading()
            assertTrue(delivered.isEmpty())

            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofSeconds(30))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (delivered.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(1)
                main.idle()
            }

            assertEquals(listOf(selected), delivered)
            verifyNoInteractions(controller)
        } finally {
            loader.cancelLoad()
            loader.stopLoading()
        }
    }

    @Test
    fun dirtyStartRetainsTheWorkerPathForACompletedRead() {
        val selected = complete()
        val loader = RecordingLocalMessageLoader(InitialRead { selected }.apply { run() })
        loader.onContentChanged()

        loader.startLoading()

        assertEquals(1, loader.loadRequests)
        assertSame(selected, loader.loadInBackground())
        verifyNoInteractions(controller)
    }

    @Test
    fun unsuccessfulReadCompletionsRetainWorkerFailureHandling() {
        val reads = listOf(
            InitialRead { error("Cancelled read must never run") }.apply { cancel(false) },
            InitialRead { null }.apply { run() },
            InitialRead { throw IOException("Synthetic local read failure") }.apply { run() },
        )

        for (read in reads) {
            val loader = RecordingLocalMessageLoader(read)

            loader.startLoading()

            assertEquals(1, loader.loadRequests)
            assertNull(loader.loadInBackground())
        }
        verifyNoInteractions(controller)
    }

    private fun startLocalLoaderSynchronously() {
        doAnswer { invocation ->
            val sourceCallbacks = invocation.getArgument<LoaderCallbacks<LocalMessage?>>(2)
            sourceCallbacks.onCreateLoader(1, null).apply {
                registerListener(1) { source, result -> sourceCallbacks.onLoadFinished(source, result) }
                startLoading()
            }
        }.whenever(loaders).restartLoader<LocalMessage?>(eq(1), isNull<Bundle>(), any())
    }

    private inner class RecordingLocalMessageLoader(read: InitialRead) : LocalMessageLoader(
        ApplicationProvider.getApplicationContext(), controller, accountId, reference, false, read,
    ) {
        var loadRequests = 0
            private set

        override fun onForceLoad() {
            loadRequests++
        }
    }

    @Test
    fun selectedReaderSharesExactAccountSnapshotWithoutAnotherLookup() {
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(complete())

        verify(accounts, never()).findById(accountId)
        verify(callbacks).onMessageDataLoadFinished(any())
        assertEquals(1, decoderStarts)
    }

    @Test
    fun selectedReaderRejectsAccountFromAnotherReference() {
        val unrelated = mock<LegacyAccount>()
        whenever(unrelated.id).thenReturn(AccountIdFactory.create())
        assertThrows(IllegalArgumentException::class.java) {
            helper.startSelectedReader(reference, unrelated, null, null)
        }

        verifyNoInteractions(loaders, callbacks)
    }

    @Test
    fun selectedReaderRejectsMovedOrDeletedTombstoneBeforeActionsOrDownload() {
        val deleted = partial()
        whenever(deleted.isSet(Flag.DELETED)).thenReturn(true)
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(deleted)

        verify(callbacks).onMessageDataLoadFailed()
        verify(callbacks, never()).onMessageDataLoadFinished(any())
        verify(controller, never()).loadMessageRemotePartial(any(), any(), any(), any())
        assertEquals(0, decoderStarts)
    }

    @Test
    fun draftEditorCannotReuseAnOrdinaryReadOfTheSameReference() {
        val raw = complete()
        val edited = complete()
        val initial = app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead { raw }
        whenever(controller.loadDraftForEditing(accountId, reference.folderId, reference.uid)).thenReturn(edited)
        val loader = app.smallthings.email.legacy.ui.message.LocalMessageLoader(
            ApplicationProvider.getApplicationContext(), controller, accountId, reference, false, initial, true,
        )

        org.junit.Assert.assertFalse(loader.isCreatedFor(reference, false))
        org.junit.Assert.assertTrue(loader.isCreatedFor(reference, true))
        org.junit.Assert.assertSame(edited, loader.loadInBackground())
        verify(controller, never()).loadMessage(accountId, reference.folderId, reference.uid)
    }

    @Test
    fun incompleteDraftRequestsFullBodyBeforeDecoderStarts() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        deliverLocal(partial())

        verify(controller).loadMessageRemote(accountId, reference.folderId, reference.uid, helper.downloadMessageListener)
        verify(controller, never()).loadMessageRemotePartial(any(), any(), any(), any())
        assertEquals(0, decoderStarts)
        verify(callbacks, never()).onMessageViewInfoLoadFinished(any())

        finishDownload()
        deliverLocal(complete())

        assertEquals(1, decoderStarts)
        verify(callbacks, never()).onMessageDataLoadFailed()
    }

    @Test
    fun intermediatePartialDatabaseUpdateWaitsButFinishedPartialFetchFailsWithoutLooping() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        deliverLocal(partial())
        deliverLocal(partial())
        verify(callbacks, never()).onMessageDataLoadFailed()

        finishDownload()
        deliverLocal(partial())

        verify(callbacks).onMessageDataLoadFailed()
        verify(controller).loadMessageRemote(accountId, reference.folderId, reference.uid, helper.downloadMessageListener)
        assertEquals(0, decoderStarts)
    }

    @Test
    fun explicitReaderRetryFetchesFreshLocalResultAfterFailure() {
        val recovered = complete()
        whenever(controller.loadSelectedReaderMessage(eq(accountId), eq(reference.folderId), eq(reference.uid), any()))
            .thenThrow(MessagingException("Fixture local read failure"))
            .thenReturn(recovered)
        helper.startSelectedReader(reference, account, null, null)
        fun currentLocalLoader() =
            (localCallbacks.onCreateLoader(1, null) as app.smallthings.email.legacy.ui.message.LocalMessageLoader)
                .apply { registerListener(1) { _, _ -> } }

        val failed = currentLocalLoader()
        val failure = failed.loadInBackground()
        assertNull(failure)
        localCallbacks.onLoadFinished(failed, failure)
        verify(callbacks).onMessageDataLoadFailed()

        verify(loaders).restartLoader<LocalMessage?>(eq(1), isNull<Bundle>(), same(localCallbacks))
        helper.retryReaderLoad(account)
        verify(loaders, times(2)).restartLoader<LocalMessage?>(eq(1), isNull<Bundle>(), same(localCallbacks))
        val fresh = currentLocalLoader()
        org.junit.Assert.assertNotSame(failed, fresh)
        val result = fresh.loadInBackground()
        assertSame(recovered, result)
        localCallbacks.onLoadFinished(fresh, result)
        verify(controller, times(2)).loadSelectedReaderMessage(eq(accountId), eq(reference.folderId), eq(reference.uid), any())
        verify(callbacks).onMessageDataLoadFinished(same(recovered))
        assertEquals(1, decoderStarts)
    }

    @Test
    fun ordinaryReaderRetainsPartialDecodeBehavior() {
        helper.asyncStartOrResumeLoadingMessage(reference, null)
        deliverLocal(partial())

        assertEquals(1, decoderStarts)
        verify(controller, never()).loadMessageRemote(any(), any(), any(), any())
    }

    @Test
    fun lateDecryptedResultCannotBeAssignedToReplacementSource() {
        val old = complete()
        val fresh = complete()
        val info = MessageViewInfo(old, false, old, "Old", true, "<p>Old</p>",
            null, emptyList(), null, null, null, emptyList(), null)
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(old)
        val originalDecoder = newDecoder()
        deliverLocal(fresh)
        val replacementDecoder = newDecoder()
        decodeCallbacks.onLoadFinished(originalDecoder, info)
        decodeCallbacks.onLoadFinished(replacementDecoder, info)
        verify(old, never()).setCachedDecryptedSubject(any())
        verify(fresh, never()).setCachedDecryptedSubject(any())
        verify(callbacks, never()).onMessageViewInfoLoadFinished(any())
    }

    @Test
    fun decryptedBodyIsDeliveredWhenSubjectCacheRaisesMessagingException() {
        assertDecryptedBodyDeliveredAfterCacheFailure(MessagingException("Synthetic subject cache failure"))
    }

    @Test
    fun decryptedBodyIsDeliveredWhenSubjectCacheDiskIsFull() {
        assertDecryptedBodyDeliveredAfterCacheFailure(SQLiteFullException("Synthetic disk full"))
    }

    private fun assertDecryptedBodyDeliveredAfterCacheFailure(failure: Exception) {
        val local = complete()
        val protectedSubject = "Synthetic protected subject"
        val decoded = MessageViewInfo(local, false, local, protectedSubject, true, "<p>Synthetic body</p>",
            null, emptyList(), null, null, null, emptyList(), null)
        doAnswer { throw failure }.whenever(local).setCachedDecryptedSubject(protectedSubject)

        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(local)
        val decoder = newDecoder()
        decodeCallbacks.onLoadFinished(decoder, decoded)
        decodeCallbacks.onLoadFinished(decoder, decoded)

        verify(local).setCachedDecryptedSubject(protectedSubject)
        verify(callbacks).onMessageViewInfoLoadFinished(same(decoded))
        verify(callbacks, never()).onMessageViewInfoLoadFailed(any())
    }

    @Test
    fun firstDecodeFailureIsDeliveredOnceAndValidResultCanReplaceIt() {
        val local = complete()
        val decoded = MessageViewInfo(local, false, local, "Retried", false, "<p>Recovered body</p>",
            "<pre>Recovered body</pre>", emptyList(), null, null, null, emptyList(), null)
        whenever(extractor.extractMessageForView(same(local), isNull(), eq(false), isNull()))
            .thenThrow(MessagingException("Synthetic MIME decode failure"))
            .thenReturn(decoded)
        helper.setIncludePlainText(true)
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(local)
        val decoder = newDecoder()
        val failure = decoder.loadInBackground()
        assertNull(failure)
        decodeCallbacks.onLoadFinished(decoder, failure)
        decodeCallbacks.onLoadFinished(decoder, failure)
        verify(callbacks).onMessageViewInfoLoadFailed(any())
        verify(callbacks, never()).onMessageViewInfoLoadFinished(any())

        val result = decoder.loadInBackground()
        assertSame(decoded, result)
        decodeCallbacks.onLoadFinished(decoder, result)
        decodeCallbacks.onLoadFinished(decoder, result)

        verify(callbacks).onMessageViewInfoLoadFinished(same(decoded))
    }

    @Test
    fun explicitPlainTextRetryRestartsOnlyFailedDecoderForSameSource() {
        val local = complete()
        val htmlExtractor = mock<MessageViewInfoExtractor>()
        val html = MessageViewInfo(local, false, local, "Synthetic HTML", false, "<p>Body</p>",
            null, emptyList(), null, null, null, emptyList(), null)
        val plain = MessageViewInfo(local, false, local, "Synthetic plain", false, "<p>Body</p>",
            "<pre>Plain</pre>", emptyList(), null, null, null, emptyList(), null)
        whenever(extractor.forHtmlDisplayOnly()).thenReturn(htmlExtractor)
        whenever(htmlExtractor.extractMessageForView(same(local), isNull(), eq(false), isNull())).thenReturn(html)
        whenever(extractor.extractMessageForView(same(local), isNull(), eq(false), isNull()))
            .thenThrow(MessagingException("Synthetic plain extraction failure"))
            .thenReturn(plain)

        helper.setIncludePlainText(false)
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(local)
        val htmlDecoder = newDecoder()
        whenever(loaders.getLoader<MessageViewInfo>(2)).thenReturn(htmlDecoder)
        assertSame(html, htmlDecoder.loadInBackground())
        htmlDecoder.deliverResult(html)
        decodeCallbacks.onLoadFinished(htmlDecoder, html)
        assertFalse(helper.retryFailedPlainTextExtraction(local))
        helper.setIncludePlainText(true)
        assertEquals(2, decoderStarts)

        val plainDecoder = newDecoder()
        whenever(loaders.getLoader<MessageViewInfo>(2)).thenReturn(plainDecoder)
        assertFalse(helper.retryFailedPlainTextExtraction(local))
        assertNull(plainDecoder.loadInBackground())
        plainDecoder.deliverResult(null)
        decodeCallbacks.onLoadFinished(plainDecoder, null)
        assertFalse(helper.retryFailedPlainTextExtraction(complete()))
        val otherDecoder = newDecoder()
        whenever(loaders.getLoader<MessageViewInfo>(2)).thenReturn(otherDecoder)
        assertFalse(helper.retryFailedPlainTextExtraction(local))
        assertEquals(2, decoderStarts)

        whenever(loaders.getLoader<MessageViewInfo>(2)).thenReturn(plainDecoder)
        assertTrue(helper.retryFailedPlainTextExtraction(local))
        assertEquals(3, decoderStarts)
        val retriedDecoder = newDecoder()
        whenever(loaders.getLoader<MessageViewInfo>(2)).thenReturn(retriedDecoder)
        assertSame(plain, retriedDecoder.loadInBackground())
        retriedDecoder.deliverResult(plain)
        decodeCallbacks.onLoadFinished(retriedDecoder, plain)
        assertFalse(helper.retryFailedPlainTextExtraction(local))

        verify(loaders).restartLoader<LocalMessage?>(eq(1), isNull<Bundle>(), same(localCallbacks))
        verify(callbacks).onMessageDataLoadFinished(same(local))
        verify(callbacks).onMessageViewInfoLoadFailed(any())
        verify(callbacks).onMessageViewInfoLoadFinished(same(plain))
        verifyNoInteractions(controller)
    }

    @Test
    fun replacementDecoderCanFailAndResetOfOldDecoderDoesNotRedeliverFailure() {
        helper.startSelectedReader(reference, account, null, null)
        deliverLocal(complete())
        val first = newDecoder()
        decodeCallbacks.onLoadFinished(first, null)

        deliverLocal(complete())
        val replacement = newDecoder()
        decodeCallbacks.onLoadFinished(replacement, null)
        decodeCallbacks.onLoaderReset(first)
        decodeCallbacks.onLoadFinished(replacement, null)

        assertEquals(2, decoderStarts)
        verify(callbacks, times(2)).onMessageViewInfoLoadFailed(any())
    }

    @Test
    fun retiredDraftSourceSuppressesAnUndeliveredDecoderFailure() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        deliverLocal(complete())
        val decoder = newDecoder()
        helper.retireFailedComposeSource()
        clearInvocations(callbacks)

        decodeCallbacks.onLoadFinished(decoder, null)

        verifyNoInteractions(callbacks)
    }

    @Test
    fun deletedDraftAccountFailsBeforeLoadingOrFetching() {
        whenever(accounts.findById(accountId)).thenReturn(null)

        helper.asyncStartOrResumeLoadingMessage(reference, null, true)

        verify(callbacks).onMessageDataLoadFailed()
        verifyNoInteractions(loaders, controller)
    }

    @Test
    fun initialMissingLocalDraftFailsRatherThanRemainingPending() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)

        deliverLocal(null)

        verify(callbacks).onMessageDataLoadFailed()
        verifyNoInteractions(controller)
        assertEquals(0, decoderStarts)
    }

    @Test
    fun failureForAnotherMessageIsIgnoredWhileMatchingFailureIsDelivered() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        deliverLocal(partial())

        helper.downloadMessageListener.loadMessageRemoteFailed(
            accountId, reference.folderId, "unrelated-message", IOException("Synthetic failure"),
        )
        shadowOf(Looper.getMainLooper()).idle()
        verify(callbacks, never()).onDownloadErrorNetworkError()

        helper.downloadMessageListener.loadMessageRemoteFailed(
            accountId, reference.folderId, reference.uid, IOException("Synthetic failure"),
        )
        shadowOf(Looper.getMainLooper()).idle()
        verify(callbacks).onDownloadErrorNetworkError()
    }

    @Test
    fun completionPublishesBeforeDestroyAndNestedMetadataOwnsTheRestart() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        val first = partial()
        val replacement = partial()
        deliverLocal(first)
        verify(first, never()).isSet(Flag.X_DOWNLOADED_PARTIAL)
        clearInvocations(callbacks, loaders)
        val changes = mutableListOf<Int>()
        doAnswer { call ->
            val id = call.getArgument<Int>(0)
            changes += id
            if (id == 1) {
                // The completed fetch is visible before the old loader is destroyed.
                deliverLocal(replacement)
                helper.asyncStartOrResumeLoadingMessageMetadata(reference)
            }
            null
        }.whenever(loaders).destroyLoader(any())

        finishDownload()

        // Nested start, outer discard and final restart each drop the decoder.
        verify(callbacks).onMessageDataLoadFailed()
        assertEquals(listOf(1, 2, 2, 2), changes)
        val current = localCallbacks.onCreateLoader(1, null) as LocalMessageLoader
        val metadata = complete()
        whenever(controller.loadMessageMetadata(accountId, reference.folderId, reference.uid)).thenReturn(metadata)
        assertSame(metadata, current.loadInBackground())
        verify(controller, never()).loadDraftForEditing(any(), any(), any())
        verify(controller, times(1)).loadMessageRemote(accountId, reference.folderId, reference.uid, helper.downloadMessageListener)
        assertEquals(0, decoderStarts)
    }

    @Test
    fun retirementIsPublishedBeforeDestroyCanDeliverTheOldHeader() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        val old = complete()
        doAnswer { call ->
            if (call.getArgument<Int>(0) == 1) deliverLocal(old)
            null
        }.whenever(loaders).destroyLoader(any())

        helper.retireFailedComposeSource()

        verifyNoInteractions(callbacks, controller)
        assertEquals(0, decoderStarts)
    }

    @Test
    fun destroyedActivityHelperIgnoresLateDownloadCompletion() {
        helper.asyncStartOrResumeLoadingMessage(reference, null, true)
        deliverLocal(partial())
        helper.onDestroyChangingConfigurations()
        clearInvocations(callbacks, loaders)

        finishDownload()

        verifyNoInteractions(callbacks, loaders)
    }

    private fun deliverLocal(message: LocalMessage?) {
        val loader = Loader<LocalMessage?>(ApplicationProvider.getApplicationContext()).apply {
            registerListener(1) { _, _ -> }
        }
        localCallbacks.onLoadFinished(loader, message)
    }

    private fun newDecoder(): LocalMessageExtractorLoader =
        (decodeCallbacks.onCreateLoader(2, null) as LocalMessageExtractorLoader).apply {
            registerListener(2) { _, _ -> }
        }

    private fun finishDownload() {
        helper.downloadMessageListener.loadMessageRemoteFinished(accountId, reference.folderId, reference.uid)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun partial(): LocalMessage = mock {
        on { isSet(Flag.X_DOWNLOADED_PARTIAL) } doReturn true
    }

    private fun complete(): LocalMessage = mock {
        on { isSet(Flag.X_DOWNLOADED_FULL) } doReturn true
    }
}
