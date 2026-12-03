package app.smallthings.email.legacy.activity

import android.content.Context
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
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
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.feature.mail.message.composer.html.MessageComposerHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider

import app.smallthings.email.legacy.view.NativeReaderProjection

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

    internal data class IdleInboxHtml(val stamp: ReaderBodyStamp, val source: String)

    internal fun idleInboxHtml(
        reference: MessageReference, databaseId: Long, account: LegacyAccount, generation: Long, active: () -> Boolean,
    ): IdleInboxHtml? {
        fun current() = active() && ReaderHtmlCache.shared.currentGeneration() == generation
        if (!current() || !account.isFinishedSetup || account.isOpenPgpProviderConfigured() ||
            accountManager.tryGetLoadedAccount(reference.accountId) !== account) return null
        val folder = localStoreProvider.existingInstance(reference.accountId)?.getFolder(reference.folderId) ?: return null
        val part = folder.getIdleInboxHtml(reference.uid) ?: return null
        val stamp = part.readerBodyStamp ?: return null
        if (part.databaseId != databaseId || !current()) return null
        val cacheOwner = ReaderHtmlCache.shared.messageAtGeneration(generation, reference.accountId.toString(),
            reference.folderId, databaseId, reference.uid) ?: return null
        val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
        val html = extractor.prepareReaderDocumentHtml(part, cacheOwner, ::current) ?: return null
        return if (current() && html.length <= 16_384) IdleInboxHtml(stamp, html) else null
    }

    internal fun folderProjectionRevisions(account: AccountId, folder: Long, ids: List<Long>): Map<Long, String> =
        localStoreProvider.existingInstance(account)?.getFolder(folder)?.getFolderProjectionRevisions(ids).orEmpty()

    /** Called serially from a drawn, idle folder. The passive sanitizer only peeks at its RAM cache. */
    internal suspend fun confirmedLayoutSource(reference: MessageReference, id: Long, account: LegacyAccount,
                                               generation: Long): Pair<String, Long>? = withContext(readerPreparation) {
        val job = currentCoroutineContext().job
        fun current() = job.isActive && generation == ReaderHtmlCache.shared.currentGeneration() &&
            accountManager.tryGetLoadedAccount(reference.accountId) === account &&
            account.isFinishedSetup && !account.isOpenPgpProviderConfigured()
        if (!current()) return@withContext null
        val folder = localStoreProvider.existingInstance(reference.accountId)?.getFolder(reference.folderId) ?: return@withContext null
        val part = folder.getFolderProjectionRoot(reference.uid, id) ?: return@withContext null
        if (!current()) return@withContext null
        val owner = ReaderHtmlCache.shared.messageAtGeneration(generation, reference.accountId.toString(), reference.folderId,
            id, reference.uid)?.authorizeCanonicalRoot(part.messagePartId) ?: return@withContext null
        val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
        extractor.prepareReaderDocumentHtml(part, owner, ::current)?.takeIf { current() }?.let { it to part.messagePartId }
    }

    internal suspend fun prepareFolderProjection(
        reference: MessageReference, databaseId: Long, account: LegacyAccount, epoch: Long,
        colors: smallthingz.ui.components.NativeColorScheme, config: app.smallthings.email.core.android.webkit.WebViewConfig,
        quote: String, original: Boolean, eligible: () -> Boolean,
    ): Boolean {
        val cache = ReaderHtmlCache.shared
        val generation = cache.currentGeneration()
        fun current() = eligible() && epoch == cache.currentProjectionEpoch() && generation == cache.currentGeneration() &&
            accountManager.tryGetLoadedAccount(reference.accountId) === account &&
            account.isFinishedSetup && !account.isOpenPgpProviderConfigured()
        if (!current()) return false
        val folder = localStoreProvider.existingInstance(reference.accountId)?.getFolder(reference.folderId) ?: return false
        val part = folder.getFolderProjectionRoot(reference.uid, databaseId) ?: return false
        if (part.databaseId != databaseId || part.messagePartId <= 0 || !current()) return false
        val owner = cache.messageAtGeneration(generation, reference.accountId.toString(), reference.folderId,
            databaseId, reference.uid)?.authorizeCanonicalRoot(part.messagePartId) ?: return false
        val extractor = messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
        val html = extractor.passiveReaderDocumentHtml(part, owner, ::current) ?: return false
        if (html.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX || !current()) return false
        val selected = ReaderHtmlCache.ProjectionOwner(epoch, reference.accountId.toString(), reference.folderId,
            databaseId, reference.uid, part.messagePartId, config.textZoom, config.autoFitWidth)
        return NativeReaderProjection(html, colors, config.useDarkMode, quote, original).also {
            it.canonicalAddress = owner.canonicalAddress
        }.preparePersistent(selected, ::current)
    }

    internal data class PreparedReaderImagePolicy(
        val reference: MessageReference,
        val databaseId: Long,
        val messagePartId: Long,
        val generation: Long,
        val htmlSettings: HtmlSettings,
        val showPictures: ShowPictures,
        val hasExternalImages: Boolean,
    )

    internal fun isCurrentReaderImagePolicy(policy: PreparedReaderImagePolicy): Boolean {
        if (ReaderHtmlCache.shared.currentGeneration() != policy.generation) return false
        val account = accountManager.findById(policy.reference.accountId) ?: return false
        return matchesImagePolicy(policy, account)
    }

    internal fun currentPressedAccount(policy: PreparedReaderImagePolicy): LegacyAccount? {
        if (ReaderHtmlCache.shared.currentGeneration() != policy.generation) return null
        val account = accountManager.tryGetLoadedAccount(policy.reference.accountId) ?: return null
        return account.takeIf { matchesImagePolicy(policy, it) }
    }

    private fun matchesImagePolicy(policy: PreparedReaderImagePolicy, account: LegacyAccount): Boolean {
        return account.isFinishedSetup && !account.isOpenPgpProviderConfigured() && account.showPictures == policy.showPictures &&
            messageReaderHtmlSettingsProvider.create() == policy.htmlSettings
    }

    internal data class NeighborDocument(
        val html: String,
        val messagePartId: Long,
        val imagePolicy: PreparedReaderImagePolicy? = null,
        val bodyStamp: ReaderBodyStamp? = null,
    )

    /** Only bounded fully cached text bodies are eligible for offline swipe display. */
    internal suspend fun neighborDocument(
        reference: MessageReference, databaseId: Long, generation: Long,
    ): NeighborDocument? =
        withContext(readerPreparation) {
            if (!canPrepareSelectedReaderHtml(reference.accountId, generation)) return@withContext null
            val folder = localStoreProvider.existingInstance(reference.accountId)?.getFolder(reference.folderId)
                ?: return@withContext null
            val part = folder.getSmallCachedSwipeBody(reference.uid) ?: return@withContext null
            if (part.databaseId != databaseId) return@withContext null
            val bodyStamp = part.readerBodyStamp ?: return@withContext null
            val job = currentCoroutineContext().job
            job.ensureActive()
            val policy = messageReaderHtmlSettingsProvider.create()
            val extractor = messageViewInfoExtractorFactory.create(policy)
            val plain = part.isMimeType("text/plain")
            val owner = ReaderHtmlCache.shared.messageAtGeneration(
                generation, reference.accountId.toString(), reference.folderId, databaseId, reference.uid,
            ) ?: return@withContext null
            val html = extractor.passiveReaderDocumentHtml(part, owner) { job.isActive } ?: return@withContext null
            if (html.length > 262144 || !canPrepareSelectedReaderHtml(reference.accountId, generation)) return@withContext null
            val hasExternalImages = Utility.hasExternalImages(html)
            val showPictures = accountManager.findById(reference.accountId)?.showPictures ?: return@withContext null
            val imagePolicy = PreparedReaderImagePolicy(
                reference, databaseId, part.messagePartId, generation, policy, showPictures, hasExternalImages,
            )
            job.ensureActive()
            NeighborDocument(html, part.messagePartId, imagePolicy, bodyStamp)
        }

    /** Returns the issuing generation if the bounded local source populated or matched the reader cache. */
    suspend fun prepareLocalReaderDocument(reference: MessageReference, sourceGeneration: Long): Long? =
        prepareLocalReaderDocument(reference, sourceGeneration, includePlainText = true, onImagePolicy = null)

    internal suspend fun resolvePressedProjection(projection: NativeReaderProjection): Boolean =
        withContext(readerPreparation) {
            currentCoroutineContext().ensureActive()
            projection.layoutSource().length <= 48 * 1024
        }

    internal suspend fun prepareLocalReaderDocument(
        reference: MessageReference,
        sourceGeneration: Long,
        expectedDatabaseId: Long? = null,
        includePlainText: Boolean = false,
        onPressedPlain: ((String, PreparedReaderImagePolicy) -> Unit)? = null,
        onPressedHtml: ((String, PreparedReaderImagePolicy) -> Unit)? = null,
        onPressedAlternativeHtml: ((String, PreparedReaderImagePolicy, ReaderBodyStamp) -> Unit)? = null,
        onImagePolicy: ((PreparedReaderImagePolicy) -> Unit)?,
    ): Long? {
        return withContext(readerPreparation) {
            val job = currentCoroutineContext().job
            try {
                if (!canPrepareSelectedReaderHtml(reference.accountId, sourceGeneration)) return@withContext null
                val store = localStoreProvider.existingInstance(reference.accountId) ?: return@withContext null
                val folder = store.getFolder(reference.folderId)
                val message = if (includePlainText) {
                    folder.getSmallCachedSwipeBody(reference.uid)
                } else {
                    folder.getSmallCachedHtmlForReader(reference.uid)
                } ?: return@withContext null
                if (expectedDatabaseId != null && message.databaseId != expectedDatabaseId) return@withContext null
                job.ensureActive()
                val policy = messageReaderHtmlSettingsProvider.create()
                val extractor = messageViewInfoExtractorFactory.create(policy)
                val owner = ReaderHtmlCache.shared.messageAtGeneration(
                    sourceGeneration, reference.accountId.toString(), reference.folderId, message.databaseId, reference.uid,
                ) ?: return@withContext null
                if (!canPrepareSelectedReaderHtml(reference.accountId, sourceGeneration)) return@withContext null
                val html = extractor.prepareReaderDocumentHtml(message, owner) { job.isActive } ?: return@withContext null
                val offerPlain = onPressedPlain != null && message.isMimeType("text/plain") && html.length <= 16384
                val offerHtml = onPressedHtml != null && message.isMimeType("text/html") &&
                    html.length <= 16384
                // Only an explicit row-press callback admits the bounded alternative proof.
                val alternativeStamp = message.readerBodyStamp?.takeIf {
                    onPressedAlternativeHtml != null && message.isMimeType("multipart/alternative") && html.length <= 16384
                }
                if (onImagePolicy != null || offerPlain || offerHtml || alternativeStamp != null) {
                    job.ensureActive()
                    val showPictures = accountManager.findById(reference.accountId)?.showPictures
                    if (showPictures != null) {
                        val imagePolicy = PreparedReaderImagePolicy(
                            reference, message.databaseId, message.messagePartId, sourceGeneration, policy, showPictures,
                            Utility.hasExternalImages(html),
                        )
                        if (isCurrentReaderImagePolicy(imagePolicy)) {
                            onImagePolicy?.invoke(imagePolicy)
                            if (offerPlain && !imagePolicy.hasExternalImages) onPressedPlain?.invoke(html, imagePolicy)
                            // Authored preparation transforms a string. The selected renderer owns all asset access.
                            if ((offerHtml || alternativeStamp != null) &&
                                (imagePolicy.hasExternalImages || resourceFreePressedHtml(html))) {
                                if (offerHtml) onPressedHtml?.invoke(html, imagePolicy)
                                if (alternativeStamp != null) onPressedAlternativeHtml?.invoke(html, imagePolicy, alternativeStamp)
                            }
                        }
                    }
                }
                sourceGeneration
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Removal, replacement or a malformed local part leaves normal selected-message loading authoritative.
                null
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

    internal fun selectedReaderRead(
        reference: MessageReference,
        generation: Long,
        preparation: SelectedReaderPreparation,
        trace: ReaderOpenQaTrace.Trace?,
        load: () -> LocalMessage,
    ): InitialRead {
        val body = SelectedReaderBody(reference, generation, trace)
        return createSelectedReaderRead(reference, generation, preparation, trace, prepareBody = { message ->
            val account = accountManager.tryGetLoadedAccount(reference.accountId)
            val prepared = account != null && body.prepare(message, account, {
                messageViewInfoExtractorFactory.create(messageReaderHtmlSettingsProvider.create())
            }) { preparation.isCurrent }
            trace?.mark(if (prepared) "selected-decode-prepared" else "selected-decode-ineligible")
            prepared
        }, load = load).also { it.selectedBody = body }
    }

    internal companion object {
        fun createSelectedReaderRead(
            reference: MessageReference,
            generation: Long,
            preparation: SelectedReaderPreparation,
            trace: ReaderOpenQaTrace.Trace?,
            prepareBody: ((LocalMessage) -> Boolean)? = null,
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
                        if (prepareBody?.invoke(message) != true) {
                            SelectedReaderHtmlSource.capture(message, generation)?.let(preparation::offer)
                        }
                    }
                } catch (_: Exception) {
                    // Optional source metadata must preserve the successful local read.
                }
            }
            message
        }
    }
}

// The input is already sanitized. A doubtful resource reference leaves the normal selected load in charge.
private val pressedHtmlResources = Regex("""<\s*(?:img|picture|svg|image|video|audio|source|object|embed|canvas|link)\b|(?:src(?:set)?|background)\s*=|url\s*\(|image(?:-set)?\s*\(|gradient\s*\(|@import|data:image/|\\""", RegexOption.IGNORE_CASE)
private fun resourceFreePressedHtml(html: String) = !pressedHtmlResources.containsMatchIn(html)
