package app.smallthings.email.legacy.activity

import android.content.Context
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import androidx.fragment.app.FragmentManager
import androidx.loader.app.LoaderManager
import app.smallthings.email.legacy.activity.MessageLoaderHelper.MessageLoaderCallbacks
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.core.android.account.LegacyAccountManager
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

    /** Called only after the active page has drawn, for one adjacent reference in its own folder. */
    suspend fun prepareLocalReaderDocument(reference: MessageReference) {
        val sourceGeneration = ReaderHtmlCache.shared.currentGeneration()
        withContext(readerPreparation) {
            try {
                if (accountManager.findById(reference.accountId) == null) return@withContext
                val store = localStoreProvider.existingInstance(reference.accountId) ?: return@withContext
                val message = store.getFolder(reference.folderId).getSmallCachedHtmlForReader(reference.uid)
                    ?: return@withContext
                currentCoroutineContext().ensureActive()
                val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create()).forReader()
                val owner = extractor.beginReaderDocument(message, sourceGeneration) ?: return@withContext
                if (accountManager.findById(reference.accountId) != null) extractor.prepareReaderDocument(message, owner)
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
}
