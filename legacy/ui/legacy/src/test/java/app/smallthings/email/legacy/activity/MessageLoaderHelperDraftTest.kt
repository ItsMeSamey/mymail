package app.smallthings.email.legacy.activity

import android.os.Bundle
import android.os.Looper
import androidx.fragment.app.FragmentManager
import androidx.loader.app.LoaderManager
import androidx.loader.app.LoaderManager.LoaderCallbacks
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalMessage
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.Mockito.clearInvocations
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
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
class MessageLoaderHelperDraftTest : LegacyMailRobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private val reference = MessageReference(accountId, 7L, "draft-11656")
    private val account = mock<LegacyAccount>()
    private val accounts = mock<LegacyAccountManager>()
    private val controller = mock<MessagingController>()
    private val callbacks = mock<MessageLoaderHelper.MessageLoaderCallbacks>()
    private val loaders = mock<LoaderManager>()
    private lateinit var helper: MessageLoaderHelper
    private lateinit var localCallbacks: LoaderCallbacks<LocalMessage?>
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
            }
            Loader<Any>(context).apply { registerListener(id) { _, _ -> } }
        }.whenever(loaders).restartLoader<Any>(any(), isNull<Bundle>(), any())
        helper = MessageLoaderHelper(context, loaders, mock<FragmentManager>(), callbacks, mock(), accounts)
    }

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
        org.junit.Assert.assertEquals(before, loader.readerGenerationFor(old))
        org.junit.Assert.assertSame(fresh, loader.loadInBackground())
        org.junit.Assert.assertEquals(cache.currentGeneration(), loader.readerGenerationFor(fresh))
        org.junit.Assert.assertEquals(-1L, loader.readerGenerationFor(old))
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
    fun ordinaryReaderRetainsPartialDecodeBehavior() {
        helper.asyncStartOrResumeLoadingMessage(reference, null)
        deliverLocal(partial())

        assertEquals(1, decoderStarts)
        verify(controller, never()).loadMessageRemote(any(), any(), any(), any())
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
