package app.smallthings.email.legacy.activity

import android.content.Context
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import androidx.fragment.app.FragmentManager
import androidx.loader.app.LoaderManager
import app.smallthings.email.legacy.activity.MessageLoaderHelper.MessageLoaderCallbacks
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.feature.mail.message.composer.html.MessageComposerHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider

class MessageLoaderHelperFactory(
    private val messageViewInfoExtractorFactory: MessageViewInfoExtractorFactory,
    private val messageReaderHtmlSettingsProvider: MessageReaderHtmlSettingsProvider,
    private val messageComposerHtmlSettingsProvider: MessageComposerHtmlSettingsProvider,
    private val accountManager: LegacyAccountManager,
    private val localStoreProvider: LocalStoreProvider,
) {
    private val readerPreparation = Dispatchers.IO.limitedParallelism(1)

    internal suspend fun prepareSelectedReaderHtml(
        reference: MessageReference,
        generation: Long,
        preparation: SelectedReaderPreparation,
        trace: ReaderOpenQaTrace.Trace?,
    ) = withContext(readerPreparation) {
        val candidate = preparation.take() ?: return@withContext
        fun isEligible() = preparation.isCurrent && canPrepareSelectedReaderHtml(reference.accountId, generation)
        if (!isEligible()) return@withContext
        currentCoroutineContext().ensureActive()
        trace?.mark("optional-source-start")
        val source = try {
            candidate.open()?.also { trace?.mark("optional-source-opened") }
        } finally {
            trace?.mark("optional-source-complete")
        } ?: return@withContext
        trace?.mark("optional-extract-start")
        try {
            val html = source.use {
                currentCoroutineContext().ensureActive()
                if (!isEligible()) return@withContext
                it.readHtml()
            } ?: return@withContext
            currentCoroutineContext().ensureActive()
            if (!isEligible()) return@withContext
            val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
            if (isEligible()) extractor.prepareSelectedReaderHtml(html, candidate.owner) { preparation.isCurrent }
        } finally {
            trace?.mark("optional-extract-end")
        }
    }

    private fun canPrepareSelectedReaderHtml(accountId: AccountId, generation: Long): Boolean {
        if (ReaderHtmlCache.shared.currentGeneration() != generation) return false
        val account = accountManager.findById(accountId) ?: return false
        return account.isFinishedSetup && !account.isOpenPgpProviderConfigured()
    }

    /** Optional HTML for one adjacent or settling page, always in the currently selected folder. */
    suspend fun prepareLocalReaderDocument(reference: MessageReference) {
        val sourceGeneration = ReaderHtmlCache.shared.currentGeneration()
        withContext(readerPreparation) {
            val job = currentCoroutineContext().job
            try {
                if (!canPrepareSelectedReaderHtml(reference.accountId, sourceGeneration)) return@withContext
                val store = localStoreProvider.existingInstance(reference.accountId) ?: return@withContext
                val message = store.getFolder(reference.folderId).getSmallCachedHtmlForReader(reference.uid)
                    ?: return@withContext
                job.ensureActive()
                val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
                val owner = ReaderHtmlCache.shared.messageAtGeneration(
                    sourceGeneration, reference.accountId.toString(), reference.folderId, message.databaseId, reference.uid,
                ) ?: return@withContext
                if (canPrepareSelectedReaderHtml(reference.accountId, sourceGeneration)) {
                    extractor.prepareReaderDocument(message, owner) { job.isActive }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Removal, replacement or a malformed local part leaves normal selected-message loading authoritative.
            }
        }
    }

    fun createForMessageView(
        context: Context,
        loaderManager: LoaderManager,
        fragmentManager: FragmentManager,
        callback: MessageLoaderCallbacks,
    ): MessageLoaderHelper {
        val htmlSettings = messageReaderHtmlSettingsProvider.create()
        val messageViewInfoExtractor = messageViewInfoExtractorFactory.create(htmlSettings).forReader()
        return MessageLoaderHelper(
            context,
            loaderManager,
            fragmentManager,
            callback,
            messageViewInfoExtractor,
            accountManager,
        )
    }

    fun createForMessageCompose(
        context: Context,
        loaderManager: LoaderManager,
        fragmentManager: FragmentManager,
        callback: MessageLoaderCallbacks,
    ): MessageLoaderHelper {
        val htmlSettings = messageComposerHtmlSettingsProvider.create()
        val messageViewInfoExtractor = messageViewInfoExtractorFactory.create(htmlSettings)
        return MessageLoaderHelper(
            context,
            loaderManager,
            fragmentManager,
            callback,
            messageViewInfoExtractor,
            accountManager,
        )
    }

    internal companion object {
        fun createSelectedReaderRead(
            reference: MessageReference,
            generation: Long,
            preparation: SelectedReaderPreparation,
            trace: ReaderOpenQaTrace.Trace?,
            load: () -> LocalMessage,
        ): InitialRead = InitialRead(generation, trace) {
            trace?.mark("local-read-start")
            val message = load()
            trace?.mark("local-read-complete")
            if (preparation.isCurrent) {
                try {
                    if (message.accountId == reference.accountId && message.uid == reference.uid &&
                        message.folder.databaseId == reference.folderId
                    ) {
                        SelectedReaderHtmlSource.capture(message, generation)?.let(preparation::offer)
                    }
                } catch (_: Exception) {
                    // Optional source metadata must preserve the successful local read.
                }
            }
            message
        }
    }
}
