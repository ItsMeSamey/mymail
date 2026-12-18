package app.smallthings.email.legacy.ui.messageview

import kotlinx.coroutines.Deferred
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.MenuHost
import androidx.fragment.app.Fragment
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.view.NativeReaderProjection
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.withContext
import app.smallthings.email.legacy.activity.MessageHomeActivity
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.activity.SelectedReaderBody
import app.smallthings.email.legacy.activity.SelectedReaderPreparation
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import androidx.recyclerview.widget.DiffUtil
import android.animation.ValueAnimator
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messagelist.MessageListViewModel

/**
 * A fragment that uses [ViewPager2] to allow the user to swipe between messages.
 *
 * Individual messages are displayed using a [MessageViewFragment].
 */
class MessageViewContainerFragment : Fragment() {
    var isActive: Boolean = false
        set(value) {
            field = value
            setMenuVisibility(value)
            pane(if (value) Pane.Show else Pane.Hide)
            (requireActivity() as MenuHost).invalidateMenu()
        }

    private var showAccountIndicator: Boolean = true

    lateinit var messageReference: MessageReference
        private set

    private var preparedImagePolicy: PreparedReaderImagePolicy? = null
    private val documentPreparation = ReaderPagePreparation(::startPageDocument)
    private val projectionWorker = Dispatchers.Default.limitedParallelism(1)
    internal class ReadyNeighbor(
        val account: app.smallthings.email.core.android.account.LegacyAccount,
        val policy: PreparedReaderImagePolicy,
        val projection: NativeReaderProjection,
    )
    private val neighborProjections = mutableMapOf<ReaderPagePreparation.Source, ReadyNeighbor>()

    private fun startPageDocument(source: ReaderPagePreparation.Source): Job = viewLifecycleOwner.lifecycleScope.launch {
        val account = currentReaderRow(source.reference)?.account ?: return@launch
        var policy: PreparedReaderImagePolicy? = null
        var html: String? = null
        val capture: (String, PreparedReaderImagePolicy) -> Unit = { text, _ -> html = text }
        loaderFactory.prepareLocalReaderDocument(source.reference, source.generation, source.databaseId,
            includePlainText = true, onPressedHtml = capture, onPressedPlain = capture, onImagePolicy = { policy = it })
        if (!documentPreparation.ownsLease(source)) return@launch
        policy?.takeIf { it.reference == source.reference && it.databaseId == source.databaseId &&
            it.generation == source.generation }?.let(::publishPreparedImagePolicy)
        val input = html ?: return@launch
        val root = view ?: return@launch
        if (!documentPreparation.ownsLease(source) || swipeReference != null || messageViewFragment?.bodyPresented != true) return@launch
        val colors = root.context.nativeReaderPalette()
        val dark = root.context.nativeThemeIsDark()
        val quote = "--${root.context.packageName.replace('.', '-')}__blockquote-default-border-color"
        val original = ViewModelProvider(requireActivity())[ReaderColorChoices::class.java].usesOriginal(source.reference)
        val projection = NativeReaderProjection(input, colors, dark, quote, original)
        val length = withContext(projectionWorker) {
            try { projection.layoutSource().length }
            catch (_: RuntimeException) { -1 }
            catch (_: LinkageError) { -1 }
        }
        if (length < 0 || view !== root || source.reference == messageReference || !documentPreparation.ownsLease(source) ||
            source.generation != ReaderHtmlCache.shared.currentGeneration()) return@launch
        when (ReaderPagerWire.projection(length, neighborProjections.size, source in neighborProjections)) {
            1 -> Unit
            2 -> neighborProjections.remove(neighborProjections.keys.first())
            else -> return@launch
        }
        val prepared = policy ?: return@launch
        neighborProjections[source] = ReadyNeighbor(account, prepared, projection)
    }

    internal fun neighborProjection(reference: MessageReference, html: String): NativeReaderProjection? {
        val source = readerDocumentSource(reference) ?: return null
        return neighborProjections[source]?.projection?.takeIf { it.source === html }
    }

    internal fun selectedNeighborProjection(
        page: MessageViewFragment, info: app.smallthings.email.legacy.mailstore.MessageViewInfo,
        account: app.smallthings.email.core.android.account.LegacyAccount,
    ): NativeReaderProjection? {
        val html = info.text ?: return null
        val reference = page.messageReference
        if (neighborProjections.isEmpty()) return null
        val row = currentReaderRow(reference) ?: return null
        val source = ReaderPagePreparation.Source(reference, row.databaseId, ReaderHtmlCache.shared.currentGeneration())
        val ready = neighborProjections[source] ?: return null
        if (ready.projection.source !== html || ready.account !== account) return null
        val policy = ready.policy
        val message = info.message as? app.smallthings.email.legacy.mailstore.LocalMessage ?: return null
        if (!ownsReaderAction(page) || message.makeMessageReference() != reference || row.account !== account ||
            policy.reference != reference || policy.databaseId != row.databaseId || message.databaseId != row.databaseId ||
            !ReaderPagerWire.reuse(policy.messagePartId, message.messagePartId, info.isMessageIncomplete, info.cryptoResultAnnotation != null) ||
            !info.attachments.isNullOrEmpty() || loaderFactory.currentPressedAccount(policy) !== account) return null
        return ready.projection
    }

    private var tracedSelection: Pair<MessageReference, ReaderOpenQaTrace.Trace>? = null

    internal fun traceFor(reference: MessageReference): ReaderOpenQaTrace.Trace? =
        tracedSelection?.takeIf { it.first == reference }?.second

    internal fun traceForAdjacentInflation(reference: MessageReference): ReaderOpenQaTrace.Trace? {
        val selected = tracedSelection ?: return null
        if (!isActive || mountedAdapter == null || mountedPagerView == null) return null
        val index = viewPager.currentItem
        if (adapter.getMessageReference(index) != selected.first) return null
        return selected.second.takeIf {
            adapter.getMessageReference(index - 1) == reference || adapter.getMessageReference(index + 1) == reference
        }
    }

    private val loaderFactory by lazy { GlobalContext.get().get<MessageLoaderHelperFactory>() }
    private class Selection(val reference: MessageReference, val ticket: Long, val press: Deferred<Long?>?) {
        var resources: SelectedReaderPreparation? = null
        var theme: SelectedReaderTheme? = null
        var decoder: SelectedReaderBody? = null
        var read: InitialRead? = null
        var inbox: InboxReaderTheme? = null
        var worker: Job? = null
    }
    private enum class Preparation { Reserve, Arm, Read, Theme, Attach, Retire }
    private var preparationState = 0L
    private var selectedPreparation: Selection? = null
    private fun owns(lease: Selection) = selectedPreparation === lease && preparationState ushr 8 == lease.ticket
    private fun preparation(event: Preparation, ticket: Long, fact: Boolean = false): Long {
        val plan = ReaderPagerWire.selectedPreparationV1(preparationState, event.ordinal, ticket, fact)
        preparationState = plan and 15L.inv()
        return plan
    }
    internal var pressedRenderer: PressedReaderDocument? = null
        private set

    internal fun holdPressedRenderer(press: PressedReaderDocument) {
        pressedRenderer?.close()
        pressedRenderer = press
    }

    internal fun releasePressedRenderer(expected: PressedReaderDocument? = pressedRenderer) {
        if (pressedRenderer !== expected) return
        pressedRenderer = null
        expected?.close()
    }

    /** Start the selected disk read in parallel with mounting the pager. Flag changes stay in the active page. */
    fun startSelectedMessageLoad(reference: MessageReference, pressedDocument: Deferred<Long?>? = null) =
        startSelectedMessageLoad(reference, pressedDocument, null)

    internal fun startSelectedMessageLoad(reference: MessageReference, pressedDocument: Deferred<Long?>?, inbox: InboxReaderTheme?) {
        val old = selectedPreparation
        val renderer = pressedRenderer
        val ticket = preparation(Preparation.Reserve, preparationState ushr 8) ushr 8
        val lease = Selection(reference, ticket, pressedDocument)
        selectedPreparation = lease
        var looseRead: InitialRead? = null
        var published = false
        try {
            disposeSelection(old, renderer, pressedDocument)
            if (!owns(lease)) return
            val trace = ReaderOpenQaTrace.takeSelection()
            trace?.mark(if (inbox == null) "selected-inbox-unlisted" else "selected-inbox-ticket")
            if (!owns(lease)) return
            val generation = ReaderHtmlCache.shared.currentGeneration()
            val resources = SelectedReaderPreparation().also { lease.resources = it }
            val theme = SelectedReaderTheme(reference, generation, trace).also { lease.theme = it }
            lateinit var read: InitialRead
            read = loaderFactory.selectedReaderRead(reference, generation, resources, trace) {
                MessagingController.getInstance().loadSelectedReaderMessage(reference.accountId, reference.folderId, reference.uid) {
                    !read.isCancelled
                }
            }
            looseRead = read
            if (!owns(lease) || preparation(Preparation.Arm, ticket, inbox != null) and 1L == 0L) return
            lease.decoder = read.selectedBody
            lease.read = read
            lease.inbox = inbox
            tracedSelection = trace?.let { reference to it }
            looseRead = null
            val worker = startPreparationWorker(reference, pressedDocument, inbox, trace, generation, resources, theme, read)
            if (owns(lease)) {
                lease.worker = worker
                published = true
            } else worker.cancel()
        } finally {
            try {
                looseRead?.cancel(false)
            } finally {
                if (!published && owns(lease)) retireSelectedPreparation()
            }
        }
    }

    private fun startPreparationWorker(
        reference: MessageReference, pressedDocument: Deferred<Long?>?, inbox: InboxReaderTheme?, trace: ReaderOpenQaTrace.Trace?,
        generation: Long, resources: SelectedReaderPreparation, theme: SelectedReaderTheme, read: InitialRead,
    ): Job = lifecycleScope.launch(Dispatchers.IO) {
        read.run()
        // If the authoritative loader already owns the unfinished read, let it proceed alone.
        if (!read.isDone) return@launch
        try {
            read.get()
        } catch (_: ExecutionException) {
            return@launch
        } catch (_: CancellationException) {
            return@launch
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return@launch
        }
        ensureActive()
        read.selectedBody?.let { body ->
            if (inbox?.matchesSelected(body, theme) != true) body.authoredInfoForProjection()?.let(theme::prepare)
        }
        try {
            // Only the optional worker joins the gesture's bounded source. The authoritative
            // InitialRead is already published to the page and never waits on this job.
            val alreadyPrepared = try {
                pressedDocument?.await() == generation
            } catch (_: CancellationException) {
                ensureActive()
                false
            }
            if (!alreadyPrepared) loaderFactory.prepareSelectedReaderHtml(reference, generation, resources, trace)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional preparation is independent of the authoritative read.
        }
    }.also { it.invokeOnCompletion { resources.close() } }

    internal fun takeSelectedTheme(
        page: MessageViewFragment, info: app.smallthings.email.legacy.mailstore.MessageViewInfo, window: android.os.IBinder?,
        account: app.smallthings.email.core.android.account.LegacyAccount,
    ): app.smallthings.email.legacy.view.NativeReaderProjection? {
        val lease = selectedPreparation ?: return null
        val theme = lease.theme ?: return null
        val reference = lease.reference
        if (page.messageReference != reference || messageReference != reference || page.parentFragment !== this) return null
        val trace = traceFor(reference)
        val pager = mountedPagerView ?: return null
        val entries = mountedAdapter ?: return null
        val itemId = entries.getPage(reference)?.itemId ?: return null
        val root = page.view
        // Both theme producers attest this cache epoch before returning a projection.
        // A synchronous observer can clear it (including account removal) after that check.
        val generation = ReaderHtmlCache.shared.currentGeneration()
        fun currentPage(): Boolean = owns(lease) && isActive && viewStateRestored && !replacingPages &&
            page.messageReference == reference && messageReference == reference && page.parentFragment === this &&
            root != null && page.view === root && window != null && root.windowToken === window &&
            mountedPagerView === pager && mountedAdapter === entries && entries.getPage(reference)?.itemId == itemId &&
            entries.getMessageReference(pager.currentItem) == reference &&
            childFragmentManager.findFragmentByTag("f$itemId") === page &&
            activity?.window?.decorView?.windowToken === window && lease.decoder?.deliveredToPage(info) == true &&
            ReaderHtmlCache.shared.currentGeneration() == generation
        if (!currentPage()) {
            trace?.mark("selected-theme-owner-miss")
            return null
        }
        if (!page.isResumed) trace?.mark("selected-theme-before-resume")
        if (!currentPage()) return null
        val plan = preparation(Preparation.Theme, lease.ticket)
        if (plan and 1L == 0L) return null
        if (plan and 2L != 0L) {
            val candidate = lease.inbox
            lease.inbox = null
            candidate?.take(info, account, window, trace?.let { it::mark })?.let {
                if (!currentPage()) return null
                theme.close()
                if (!currentPage()) return null
                traceFor(candidate.reference)?.mark("selected-inbox-theme-hit")
                return it.takeIf { currentPage() }
            }
        }
        if (!currentPage()) return null
        return theme.take(info, window)?.takeIf { currentPage() }
    }

    private fun retireSelectedPreparation() {
        val lease = selectedPreparation
        val renderer = pressedRenderer
        if (lease != null) preparation(Preparation.Retire, lease.ticket)
        selectedPreparation = null
        disposeSelection(lease, renderer)
    }

    private fun disposeSelection(lease: Selection?, renderer: PressedReaderDocument?, carried: Deferred<Long?>? = null) {
        try {
            lease?.theme?.close()
            // A transferred read is no longer a resource of this slot.
            lease?.read?.cancel(false)
            releasePressedRenderer(renderer)
        } finally {
            val press = lease?.press
            try {
                if (press != null && press !== carried && press !== selectedPreparation?.press && !press.isCancelled) press.cancel()
            } finally {
                lease?.resources?.close()
                lease?.worker?.cancel()
            }
        }
    }

    internal fun takeInitialRead(reference: MessageReference): InitialRead? {
        val lease = selectedPreparation ?: return null
        val read = lease.read ?: return null
        if (lease.reference != reference || !owns(lease) || preparation(Preparation.Read, lease.ticket) and 1L == 0L) return null
        lease.read = null
        return read
    }

    internal fun ownsReaderDocument(reference: MessageReference): Boolean =
        isActive && (messageReference == reference || readerDocumentSource(reference)?.let(documentPreparation::owns) == true)

    internal fun currentReaderRow(reference: MessageReference): MessageListItem? {
        val info = currentMessageList ?: return null
        return info.messageListItems.getOrNull(info.readerMailbox.positionOf(reference))?.takeIf { it.messageReference == reference }
    }

    private fun readerDocumentSource(reference: MessageReference): ReaderPagePreparation.Source? {
        val row = currentReaderRow(reference) ?: return null
        return ReaderPagePreparation.Source(reference, row.databaseId, ReaderHtmlCache.shared.currentGeneration())
    }

    private var userRequestedRichBody = false

    internal fun opensAsPlainText(reference: MessageReference): Boolean {
        if (userRequestedRichBody) return false
        val plain = arguments?.getString(ARG_PLAIN_REFERENCE) ?: return false
        return plain == reference.toIdentityString()
    }

    internal fun chooseRichBody(reference: MessageReference) {
        if (opensAsPlainText(reference)) userRequestedRichBody = true
    }

    private fun preparePageDocument(source: ReaderPagePreparation.Source, swipeOwned: Boolean = false) {
        if (opensAsPlainText(source.reference)) return
        documentPreparation.prepare(source, fragmentListener.listOwnsPressedDocument(source.reference), swipeOwned)
    }

    internal fun bindPreparedImagePolicy(reference: MessageReference, page: MessageViewFragment) {
        preparedImagePolicy?.takeIf { it.reference == reference }?.let(page::bindPendingImagePolicy)
    }

    internal fun publishPreparedImagePolicy(policy: PreparedReaderImagePolicy) {
        if (!isActive || !viewStateRestored || policy.reference.accountId != messageReference.accountId ||
            policy.reference.folderId != messageReference.folderId) return
        val info = currentMessageList ?: return
        val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(policy.reference)) ?: return
        if (row.messageReference != policy.reference || row.databaseId != policy.databaseId ||
            row.threadCount > 1 || row.hasAttachments || row.isMessageEncrypted ||
            row.isInOutbox || row.folderId == row.account.draftsFolderId ||
            loaderFactory.currentPressedAccount(policy) !== row.account) return
        preparedImagePolicy = policy
        val itemId = adapter.getPage(policy.reference)?.itemId ?: return
        (childFragmentManager.findFragmentByTag("f$itemId") as? MessageViewFragment)?.bindPendingImagePolicy(policy)
    }

    internal val readerSwipeScroll: View?
        get() = messageViewFragment?.view?.findViewById(R.id.message_scrollview)

    internal fun needsSwipeRenderer(): Boolean {
        val selected = messageViewFragment ?: return false
        if (!isActive || !viewStateRestored || replacingPages || !selected.bodyPresented ||
            view?.isShown != true || viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return false
        val scroll = readerSwipeScroll ?: return false
        if (!scroll.isLaidOut || !scroll.isShown || scroll.scrollX != 0 || scroll.scrollY != 0) return false
        val info = currentMessageList ?: return false
        val children = childFragmentManager.fragments
        if (children.any { it is MessageViewFragment && it.holdsSwipeRenderer }) return false
        val position = adapter.mailbox.positionOf(messageReference)
        if (position < 0) return false
        fun eligible(index: Int): Boolean {
            val ref = adapter.mailbox.referenceAtOrNull(index) ?: return false
            if (ref.accountId != messageReference.accountId || ref.folderId != messageReference.folderId ||
                children.any { it is MessageViewFragment && it.ownsSwipeReference(ref) && it.readerLoadStarted }) return false
            val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(ref)) ?: return false
            return row.messageReference == ref && row.isEligibleForReaderSwipeSpare()
        }
        return eligible(position - 1) || eligible(position + 1)
    }

    // List publications carry no body revision. Only the opportunity to read B again may survive.
    private data class PreviewOffer(
        val selected: MessageReaderPage,
        val next: MessageReaderPage,
        val row: MessageListItem,
        val selectedIndex: Int,
        val offset: Int,
        val selectedDatabaseId: Long?,
        val threaded: Boolean,
        val generation: Long,
    ) {
        fun matches(info: MessageListInfo): Boolean {
            if (info.showingThreadedList != threaded || ReaderHtmlCache.shared.currentGeneration() != generation) return false
            val a = info.readerMailbox.positionOf(selected.reference)
            val b = info.readerMailbox.positionOf(next.reference)
            when (ReaderPagerWire.renewal(selectedIndex, offset, a, b)) {
                1 -> {
                    val selectedRow = info.messageListItems[a]
                    if (selectedRow.databaseId != selectedDatabaseId || selectedRow.account !== row.account) return false
                }
                2 -> if (info.messageListItems[b].uniqueId == selected.itemId) return false
                else -> return false
            }
            val nextRow = info.messageListItems[b]
            return nextRow.account === row.account && nextRow == row && nextRow.isEligibleForReaderSwipeSpare()
        }
    }

    private var previewOffer: PreviewOffer? = null

    private fun forgetPreviewOffer() {
        previewOffer = null
    }

    private var idleNextPage: MessageViewFragment? = null

    private var pendingPreviewLayout: androidx.core.view.OneShotPreDrawListener? = null

    private fun cancelPreviewLayout() {
        pendingPreviewLayout?.removeListener()
        pendingPreviewLayout = null
    }

    private var cancelIdleNextScroll: (() -> Unit)? = null

    private fun takeIdleNextPage(): MessageViewFragment? {
        forgetPreviewOffer()
        cancelPreviewLayout()
        cancelIdleNextScroll?.invoke()
        cancelIdleNextScroll = null
        return idleNextPage.also { idleNextPage = null }
    }

    private var lastNavigationOffset = 1

    private fun idleNeighbor(): MessageReaderPage? {
        val info = currentMessageList ?: return null
        val index = viewPager.currentItem
        val pages = adapter.mailbox.pages
        if (pages.getOrNull(index)?.reference != messageReference) return null
        val previous = pages.getOrNull(index - 1)
        val next = pages.getOrNull(index + 1)
        // The adapter can still show the previous list while an ordered diff is in flight.
        val published = info.readerMailbox
        val position = published.positionOf(messageReference)
        if (position >= 0) {
            if (previous?.reference != published.referenceAtOrNull(position - 1) ||
                next?.reference != published.referenceAtOrNull(position + 1)) return null
        } else if (index != 0 || next?.reference != published.referenceAtOrNull(0)) {
            return null
        }
        fun hasBody(page: MessageReaderPage): Boolean? {
            val ref = page.reference
            if (ref.accountId != messageReference.accountId || ref.folderId != messageReference.folderId) return false
            val row = info.messageListItems.getOrNull(published.positionOf(ref)) ?: return false
            if (row.messageReference != ref || !row.isEligibleForReaderSwipeSpare()) return false
            val child = childFragmentManager.findFragmentByTag("f${page.itemId}") as? MessageViewFragment ?: return null
            if (!child.ownsSwipeReference(ref)) return null
            if (child.readerLoadStarted) return false
            return child.idleEnvelopeHasBody(row)
        }
        fun state(page: MessageReaderPage?): Int = if (page == null) 0 else when (hasBody(page)) {
            null -> 1
            false -> 2
            true -> 3
        }
        return when (ReaderPagerWire.preview(state(previous), state(next), lastNavigationOffset)) {
            1 -> next
            -1 -> previous
            else -> null
        }
    }

    internal fun requestIdleNextPreview() {
        val root = view ?: return
        if (pendingPreviewLayout != null || idleNextPage != null || !readyForIdleNext(requireLayout = false)) return
        val selected = messageViewFragment ?: return
        val entry = idleNeighbor() ?: return
        fun offer(): Boolean {
            if (view !== root || messageViewFragment !== selected || idleNeighbor() !== entry ||
                !readyForIdleNext()) return false
            val child = childFragmentManager.findFragmentByTag("f${entry.itemId}") as? MessageViewFragment ?: return false
            if (!child.ownsSwipeReference(entry.reference) || !child.hasIdlePreviewLayout()) return false
            startIdleNextPreview(child, entry)
            return true
        }
        if (offer()) return
        // The first selected frame increases the pager limit. Its neighbor mounts during the ensuing layout.
        // One traversal only. The child schedules the MIME read on a fresh queue idle after this callback.
        pendingPreviewLayout = androidx.core.view.OneShotPreDrawListener.add(root) {
            pendingPreviewLayout = null
            offer()
        }
    }

    private fun startIdleNextPreview(child: MessageViewFragment, entry: MessageReaderPage) {
        if (opensAsPlainText(entry.reference)) return
        forgetPreviewOffer()
        currentMessageList?.let { info ->
            val selectedIndex = viewPager.currentItem
            val selected = adapter.mailbox.pages.getOrNull(selectedIndex) ?: return@let
            val offset = adapter.mailbox.positionOf(entry.reference) - selectedIndex
            val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(entry.reference)) ?: return@let
            val selectedId = info.messageListItems.getOrNull(info.readerMailbox.positionOf(selected.reference))?.databaseId
            previewOffer = PreviewOffer(selected, entry, row, selectedIndex, offset, selectedId,
                info.showingThreadedList, ReaderHtmlCache.shared.currentGeneration())
        }
        idleNextPage = child
        val started = child.startIdleNextPreview(onDecline = {
            if (idleNextPage === child) takeIdleNextPage()
        }) { allowGesture ->
            idleNextPage === child && readyForIdleNext(allowGesture) && idleNeighbor() === entry &&
                childFragmentManager.findFragmentByTag("f${entry.itemId}") === child
        }
        if (!started) {
            takeIdleNextPage()
            return
        }
        val scroll = checkNotNull(readerSwipeScroll)
        val observer = scroll.viewTreeObserver
        val listener = android.view.ViewTreeObserver.OnScrollChangedListener {
            if (scroll.scrollX != 0 || scroll.scrollY != 0) interruptIdleNextPreview(keepSubmitted = false)
        }
        observer.addOnScrollChangedListener(listener)
        cancelIdleNextScroll = { if (observer.isAlive) observer.removeOnScrollChangedListener(listener) }
    }

    private fun readyForIdleNext(allowGesture: Boolean = false, requireLayout: Boolean = true): Boolean {
        if (!isActive || !viewStateRestored || replacingPages || (!allowGesture && swipeReference != null) ||
            messageViewFragment?.bodyPresented != true ||
            adapter.getMessageReference(viewPager.currentItem) != messageReference || (!allowGesture && viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE)) return false
        val scroll = readerSwipeScroll ?: return false
        if (!scroll.isShown || (requireLayout && (!scroll.isLaidOut || scroll.isLayoutRequested)) || scroll.scrollX != 0 || scroll.scrollY != 0) return false
        return (activity as? app.smallthings.email.legacy.activity.MessageHomeActivity)?.permitsIdleNextPreview(this, allowGesture, requireLayout) == true
    }

    internal fun retireIdlePreviewOnOwnerLoss() = pane(Pane.OwnerLoss)

    internal fun interruptIdleNextPreview(keepSubmitted: Boolean) {
        forgetPreviewOffer()
        cancelPreviewLayout()
        val page = idleNextPage ?: return
        if (keepSubmitted && page.hasSubmittedIdleNext()) return
        takeIdleNextPage()
        page.cancelIdleNextPreview()
    }

    internal fun prepareNextInFolder(reference: MessageReference) {
        if (!isActive || !viewStateRestored || messageReference != reference || viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        // Mount each adjacent native shell after the first selected body draw. The selected loader
        // remains the only owner of crypto, downloads, WebView dispatch and mark-as-read.
        if (viewPager.offscreenPageLimit != 1) viewPager.offscreenPageLimit = 1
        (activity as? app.smallthings.email.legacy.activity.MessageHomeActivity)?.requestReaderSwipeSpare(this)
        val position = viewPager.currentItem
        val neighbors = ArrayList<ReaderPagePreparation.Source>(2)
        fun include(index: Int) {
            val ref = adapter.getMessageReference(index) ?: return
            if (ref.accountId != reference.accountId || ref.folderId != reference.folderId || opensAsPlainText(ref)) return
            val row = currentReaderRow(ref) ?: return
            val generation = ReaderHtmlCache.shared.currentGeneration()
            val page = adapter.getPage(ref)
            val child = page?.let { childFragmentManager.findFragmentByTag("f${it.itemId}") } as? MessageViewFragment
            if (child?.ownsDrawnNeighbor(row, generation) != true) {
                neighbors.add(ReaderPagePreparation.Source(ref, row.databaseId, generation))
            }
        }
        include(position + lastNavigationOffset)
        include(position - lastNavigationOffset)
        neighborProjections.keys.retainAll(neighbors)
        documentPreparation.prepareNeighbors(neighbors) { fragmentListener.listOwnsPressedDocument(it.reference) }
    }

    override fun onDestroy() {
        retireSelectedPreparation()
        tracedSelection = null
        super.onDestroy()
    }

    private var activeMessageReference: MessageReference? = null
    private var restoredPage: MessageReaderPage? = null
    private val fragmentIds = MessageReaderFragmentIds()
    private var replacingPages = false
    private var viewStateRestored = false
    private var listViewModel: MessageListViewModel? = null
    private var pager: MessageReaderPager? = null
    private val messageListObserver = Observer<MessageListInfo>(::onReaderListChanged)

    internal fun onReaderListChanged(info: MessageListInfo) {
        val pager = pager ?: return
        val previous = previewOffer
        interruptIdleNextPreview(keepSubmitted = false)
        documentPreparation.keepCurrentSource(::readerDocumentSource)
        pager.submit(info.readerMailbox)
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().forEach { child ->
            if (child.view != null) child.refreshLoadingHeader(info)
        }
        if (previous != null && previous.matches(info)) renewPreviewOffer(previous)
    }

    private fun renewPreviewOffer(previous: PreviewOffer) {
        val root = view ?: return
        val pool = ReaderBodyPool.from(root.context) ?: return
        fun stillOwnsOffer() = view === root && previous.generation == ReaderHtmlCache.shared.currentGeneration() &&
            readyForIdleNext(requireLayout = false) &&
            adapter.getPage(messageReference) == previous.selected && idleNeighbor() == previous.next
        if (!stillOwnsOffer()) return
        if (pool.hasReady) requestIdleNextPreview()
    }

    internal val currentMessageList: MessageListInfo?
        get() = listViewModel?.getMessageListLiveData()?.value

    private lateinit var fragmentListener: MessageViewContainerListener
    private var mountedPagerView: ViewPager2? = null
    private var mountedAdapter: MessageViewContainerAdapter? = null
    private val viewPager: ViewPager2 get() = checkNotNull(mountedPagerView)
    private val adapter: MessageViewContainerAdapter get() = checkNotNull(mountedAdapter)

    private val messageViewFragment: MessageViewFragment?
        get() {
            if (!isResumed) return null
            val itemId = mountedAdapter?.getPage(messageReference)?.itemId ?: return null

            // FragmentStateAdapter identifies each page by its stable item ID.
            return childFragmentManager.findFragmentByTag("f$itemId") as? MessageViewFragment
        }

    internal fun onPanePresentationChanged() {
        if (view == null) return
        // Include retained swipe neighbors without selecting them or restarting the body pipeline.
        for (page in childFragmentManager.fragments) {
            if (page is MessageViewFragment) page.onPanePresentationChanged()
        }
        (activity as? MenuHost)?.invalidateMenu()
    }

    internal fun ownsReaderAction(page: MessageViewFragment): Boolean {
        val pager = mountedPagerView ?: return false
        val child = page.view ?: return false
        if ((activity as? MessageHomeActivity)?.ownsReaderPane(this) == false) return false
        return isActive && isResumed && viewStateRestored && !replacingPages && view?.isShown == true &&
            page.isResumed && page.messageReference == messageReference && messageViewFragment === page &&
            mountedAdapter?.getMessageReference(pager.currentItem) == messageReference &&
            child.isAttachedToWindow && child.isShown && child.windowToken === activity?.window?.decorView?.windowToken
    }

    private var navigationActionEpoch = 0L

    internal fun stableReaderActionEpoch(page: MessageViewFragment): Long? =
        navigationActionEpoch.takeIf {
            mountedPagerView?.scrollState == ViewPager2.SCROLL_STATE_IDLE && ownsReaderAction(page)
        }

    internal fun readerForMcpFormat(): MessageViewFragment? {
        val pagerView = mountedPagerView ?: return null
        if (!isActive || !viewStateRestored || replacingPages || view?.isShown != true ||
            pagerView.scrollState != ViewPager2.SCROLL_STATE_IDLE ||
            mountedAdapter?.getMessageReference(pagerView.currentItem) != messageReference
        ) return null
        return messageViewFragment
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        userRequestedRichBody = savedInstanceState?.getBoolean(STATE_USER_REQUESTED_RICH_BODY) == true

        messageReference = if (savedInstanceState == null) {
            MessageReference.parse(arguments?.getString(ARG_REFERENCE))
                ?: error("Missing argument $ARG_REFERENCE")
        } else {
            MessageReference.parse(savedInstanceState.getString(STATE_MESSAGE_REFERENCE))
                ?: error("Missing state $STATE_MESSAGE_REFERENCE")
        }
        if (savedInstanceState?.containsKey(STATE_PAGE_ID) == true) {
            restoredPage = MessageReaderPage(messageReference, savedInstanceState.getLong(STATE_PAGE_ID))
        }

        showAccountIndicator = arguments?.getBoolean(ARG_SHOW_ACCOUNT_INDICATOR) ?: showAccountIndicator
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        selectedPreparation?.let { lease ->
            val theme = lease.theme ?: return@let
            val activity = requireActivity()
            val window = activity.window.decorView.windowToken
            if (window != null && owns(lease) &&
                preparation(Preparation.Attach, lease.ticket, pressedRenderer?.hasLease == true) and 1L != 0L) {
                val choices = androidx.lifecycle.ViewModelProvider(activity)[ReaderColorChoices::class.java]
                if (owns(lease)) theme.capture(context, window, choices.usesOriginal(lease.reference))
            }
        }

        fragmentListener = try {
            context as MessageViewContainerListener
        } catch (_: ClassCastException) {
            throw ClassCastException("This fragment must be attached to a MessageViewContainerListener")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.message_view_container, container, false)
        mountedAdapter = MessageViewContainerAdapter(this, showAccountIndicator, fragmentIds)

        val resources = inflater.context.resources
        val pageMargin = resources.getDimension(R.dimen.message_view_pager_page_margin).toInt()

        mountedPagerView = view.findViewById(R.id.message_viewpager)
        (view as TouchInterceptView).onHorizontalIntent = { direction ->
            if (isActive && viewStateRestored && !replacingPages) {
                val selected = adapter.mailbox.positionOf(messageReference)
                if (selected >= 0) prepareSwipeTarget(selected + direction)
            }
        }
        view.onHorizontalEnd = { cancelled ->
            if (cancelled || viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
                adapter.getMessageReference(viewPager.currentItem) != swipeReference) keepSwipeTarget(null)
        }
        viewPager.isUserInputEnabled = true
        viewPager.offscreenPageLimit = ViewPager2.OFFSCREEN_PAGE_LIMIT_DEFAULT
        viewPager.setPageTransformer(MarginPageTransformer(pageMargin))
        viewPager.registerOnPageChangeCallback(pageChangeCallback)

        val recyclerView = viewPager.getChildAt(0) as? RecyclerView
        recyclerView?.reduceHorizontalDragSensitivity(
            viewPager = viewPager,
            threshold = VIEW_PAGER_SWIPE_THRESHOLD,
            velocityThreshold = VIEW_PAGER_SWIPE_VELOCITY_THRESHOLD,
        )

        recyclerView?.let(::installDrawnPageSnap)
        return view
    }

    private var restorePageSnap: (() -> Unit)? = null

    /** Keep AndroidX destination selection and scroll callbacks. A verified neighbor can finish
     * the remaining fling at its release velocity without waiting for another body. */
    private fun installDrawnPageSnap(list: RecyclerView) {
        val snap = list.onFlingListener as? PagerSnapHelper ?: return
        val interpolator = DecelerateInterpolator()
        val listener = object : RecyclerView.OnFlingListener() {
            override fun onFling(velocityX: Int, velocityY: Int): Boolean =
                finishReadyFling(velocityX, velocityY) || snap.onFling(velocityX, velocityY)

            private fun finishReadyFling(velocityX: Int, velocityY: Int): Boolean {
                val pager = mountedPagerView ?: return false
                val entries = mountedAdapter ?: return false
                if (!isActive || replacingPages || !viewStateRestored || pager.isFakeDragging ||
                    pager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING ||
                    (pager.parent as? TouchInterceptView)?.isSinglePointerGesture != true || velocityX == 0
                ) return false
                val layout = list.layoutManager ?: return false
                val position = snap.findTargetSnapPosition(layout, velocityX, velocityY)
                val page = entries.mailbox.pages.getOrNull(position) ?: return false
                if (kotlin.math.abs(position - entries.mailbox.positionOf(messageReference)) != 1 ||
                    !isReadySnapPage(page) || !ValueAnimator.areAnimatorsEnabled() ||
                    list.context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
                ) return false
                val target = layout.findViewByPosition(position) ?: return false
                val dx = snap.calculateDistanceToFinalSnap(layout, target)?.get(0) ?: return false
                val scale = Settings.Global.getFloat(list.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                val duration = readerReadySnapDuration(dx, list.width, velocityX, scale) ?: return false
                list.smoothScrollBy(dx, 0, interpolator, duration)
                return true
            }
        }
        list.onFlingListener = listener
        restorePageSnap = { if (list.onFlingListener === listener) list.onFlingListener = snap }
    }

    private fun isReadySnapPage(page: MessageReaderPage): Boolean {
        val row = currentReaderRow(page.reference) ?: return false
        val child = childFragmentManager.findFragmentByTag("f${page.itemId}") as? MessageViewFragment ?: return false
        return child.hasReadySnapFrame(row, ReaderHtmlCache.shared.currentGeneration())
    }

    private enum class Pane { Show, Hide, Stop, OwnerLoss, Scroll, Select }
    private enum class Effect {
        Done, Activate, Interrupt, ClearSwipe, DropNeighbors, PauseChildren, Release,
        RetireWire, RetirePredictions, Settle, InvalidateMenu, BlockDiff, ResumeDiff, Confirm,
    }

    // No list or child reference survives an effect. Retirement and settling
    // may both synchronously replace the current page and/or the pager itself.
    private fun pane(event: Pane, scroll: Int = 0, position: Int = RecyclerView.NO_POSITION) {
        var effects = ReaderPagerWire.pane(event.ordinal, scroll, viewStateRestored && !replacingPages)
        while (effects != 0) {
            when (Effect.entries[effects and 15]) {
                Effect.Activate -> messageViewFragment?.onReaderSelected()
                Effect.Interrupt -> interruptIdleNextPreview(keepSubmitted = false)
                Effect.ClearSwipe -> keepSwipeTarget(null)
                Effect.DropNeighbors -> {
                    documentPreparation.clear()
                    neighborProjections.clear()
                    preparedImagePolicy = null
                }
                Effect.PauseChildren -> if (isAdded) childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
                    .forEach { it.retirePendingImagePolicy(); it.pauseSelectedFrame() }
                Effect.Release -> retireSelectedPreparation()
                Effect.RetireWire -> app.smallthings.email.legacy.view.ConfirmedForegroundWire.retire()
                Effect.RetirePredictions -> if (isAdded) childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
                    .forEach { it.retireConfirmedLayoutRead(); it.cancelClaimedIdlePreview() }
                Effect.Settle -> setActiveMessage(if (event == Pane.Select) position else viewPager.currentItem, pagerIdle = true)
                Effect.InvalidateMenu -> {
                    navigationActionEpoch++
                    messageViewFragment?.retireReaderActionMenu()
                }
                Effect.BlockDiff -> pager?.setScrolling(true)
                Effect.ResumeDiff -> pager?.setScrolling(false)
                Effect.Confirm -> {
                    prepareSwipeTarget(position)
                    val target = adapter.mailbox.pages.getOrNull(position) ?: return
                    if (isResumed && isSwipeTarget(target.reference) && target.reference != messageReference &&
                        messageViewFragment?.bodyPresented == true && !opensAsPlainText(target.reference)) {
                        val child = childFragmentManager.findFragmentByTag("f${target.itemId}") as? MessageViewFragment
                        child?.prepareConfirmedLayout()
                    }
                }
                Effect.Done -> return
            }
            effects = effects ushr 4
        }
    }

    private val pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
        private var lastDragTarget = RecyclerView.NO_POSITION

        override fun onPageScrollStateChanged(state: Int) {
            lastDragTarget = RecyclerView.NO_POSITION
            pane(Pane.Scroll, state)
        }

        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (!isActive || replacingPages || !viewStateRestored || positionOffsetPixels <= 0 ||
                viewPager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) return
            val selected = adapter.mailbox.positionOf(messageReference)
            val target = readerDragTarget(selected, position, lastDragTarget) ?: return
            lastDragTarget = target
            prepareSwipeTarget(target)
        }

        override fun onPageSelected(position: Int) {
            if (!viewStateRestored || replacingPages || position != viewPager.currentItem) return
            pane(Pane.Select, viewPager.scrollState, position)
        }
    }

    private var swipeReference: MessageReference? = null

    internal fun isSwipeTarget(reference: MessageReference) = isActive && swipeReference == reference

    private fun keepSwipeTarget(reference: MessageReference?) {
        if (swipeReference == reference) return
        app.smallthings.email.legacy.view.ConfirmedForegroundWire.retire()
        val old = swipeReference
        swipeReference = reference
        old?.let(documentPreparation::retireSwipe)
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
            .firstOrNull { it.view != null && it.ownsSwipeReference(old) }?.let {
                it.retireConfirmedLayoutRead()
                it.retireSwipeDocument()
            }
    }

    private fun prepareSwipeTarget(position: Int) {
        val page = adapter.mailbox.pages.getOrNull(position)
        if (page == null || !isActive || page.reference == messageReference ||
            page.reference.accountId != messageReference.accountId || page.reference.folderId != messageReference.folderId
        ) {
            interruptIdleNextPreview(keepSubmitted = false)
            keepSwipeTarget(null)
            return
        }
        pressedRenderer?.let { press ->
            if (press.reference == messageReference && messageViewFragment?.bodyPresented == true) {
                val source = currentMessageList?.let { list ->
                    list.messageListItems.getOrNull(list.readerMailbox.positionOf(messageReference))
                }
                val stage = activity?.findViewById<View>(R.id.reader_pressed_document_stage)
                if (source != null && press.isUnusedListStage(source, stage)) releasePressedRenderer(press)
            }
        }
        keepSwipeTarget(page.reference)
        val targetSource = readerDocumentSource(page.reference)
        // A live return page can decline all gesture rendering. Drop the opposite read before that early exit.
        if (targetSource == null) documentPreparation.clear() else documentPreparation.prioritizeSwipeRenderer(targetSource)
        val prediction = takeIdleNextPage()
        if (prediction != null && !prediction.claimIdleNextPreview(page.reference) { readyForIdleNext(allowGesture = true) }) {
            prediction.cancelIdleNextPreview()
        }
        val child = childFragmentManager.findFragmentByTag("f${page.itemId}") as? MessageViewFragment
        child?.revalidatePendingImagePolicy()
        if (child?.prepareSwipeDocument() == true || child?.readerLoadStarted == true) return
        targetSource?.let { preparePageDocument(it, swipeOwned = true) }
    }

    internal fun prioritizeSwipeRenderer(source: ReaderPagePreparation.Source) {
        documentPreparation.prioritizeSwipeRenderer(source)
    }

    internal fun prepareSwipeDocumentFallback(source: ReaderPagePreparation.Source, owner: MessageViewFragment) {
        val reference = source.reference
        if (!viewStateRestored || replacingPages || !isSwipeTarget(reference) || reference == messageReference ||
            owner.view == null || owner.readerLoadStarted || readerDocumentSource(reference) != source) return
        val itemId = adapter.getPage(reference)?.itemId ?: return
        if (childFragmentManager.findFragmentByTag("f${itemId}") !== owner) return
        preparePageDocument(source, swipeOwned = true)
    }

    internal fun retireSwipeDocumentFallback(reference: MessageReference, owner: MessageViewFragment) {
        if (!viewStateRestored || !isSwipeTarget(reference)) return
        val itemId = adapter.getPage(reference)?.itemId ?: return
        if (childFragmentManager.findFragmentByTag("f$itemId") === owner) documentPreparation.retireSwipe(reference)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // The child FragmentManager can already hold reader fragments restored after process death.
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().forEach { child ->
            val itemId = child.tag?.removePrefix("f")?.toLongOrNull() ?: return@forEach
            fragmentIds.remember(MessageReaderPage(child.messageReference, itemId))
        }
        pager = MessageReaderPager(
            viewLifecycleOwner.lifecycleScope, fragmentIds, messageReference, restoredPage,
            commit = ::installPages,
        )
        viewStateRestored = true
        observeMessageList()
    }

    override fun onStop() {
        pane(Pane.Stop)
        super.onStop()
    }

    override fun onDestroyView() {
        pane(Pane.Stop)
        pager?.close()
        pager = null
        viewStateRestored = false
        restoredPage = adapter.getPage(messageReference) ?: restoredPage
        (viewPager.parent as? TouchInterceptView)?.apply {
            onHorizontalIntent = null
            onHorizontalEnd = null
        }
        restorePageSnap?.invoke()
        restorePageSnap = null
        viewPager.unregisterOnPageChangeCallback(pageChangeCallback)
        viewPager.adapter = null
        mountedAdapter = null
        mountedPagerView = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_USER_REQUESTED_RICH_BODY, userRequestedRichBody)
        outState.putString(STATE_MESSAGE_REFERENCE, messageReference.toIdentityString())
        val page = mountedAdapter?.getPage(messageReference) ?: restoredPage
        page?.let { outState.putLong(STATE_PAGE_ID, it.itemId) }
    }

    fun setViewModel(viewModel: MessageListViewModel) {
        if (listViewModel === viewModel) return
        interruptIdleNextPreview(keepSubmitted = false)
        listViewModel?.getMessageListLiveData()?.removeObserver(messageListObserver)
        listViewModel = viewModel
        if (viewStateRestored) observeMessageList()
    }

    private fun observeMessageList() {
        val liveData = listViewModel?.getMessageListLiveData()
        pager?.submit(liveData?.value?.readerMailbox ?: MessageReaderMailbox.EMPTY)
        liveData?.observe(viewLifecycleOwner, messageListObserver)
    }

    private fun installPages(pages: MessageReaderMailbox, position: Int, diff: DiffUtil.DiffResult?) {
        val initialTrace = traceFor(messageReference)?.takeIf { viewPager.adapter == null }
        initialTrace?.mark("pager-initial-publication-start")
        // Intermediate ViewPager2 callbacks refer to the old positions until the selected identity is placed.
        replacingPages = true
        try {
            adapter.mailbox = pages
            if (viewPager.adapter == null) {
                viewPager.adapter = adapter
            } else {
                checkNotNull(diff).dispatchUpdatesTo(adapter)
            }
            if (position != viewPager.currentItem) viewPager.setCurrentItem(position, false)
        } finally {
            replacingPages = false
        }
        restoredPage = null
        setActiveMessage(position, pagerIdle = viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE)
        if (messageViewFragment?.bodyPresented == true) prepareNextInFolder(messageReference)
        initialTrace?.mark("pager-initial-publication-complete")
    }

    private fun setActiveMessage(position: Int, pagerIdle: Boolean = false) {
        val newMessageReference = adapter.getMessageReference(position) ?: return
        if (newMessageReference != activeMessageReference) {
            val predicted = takeIdleNextPage()
            if (predicted != null && !predicted.claimIdleNextPreview(newMessageReference, mayReveal = null)) {
                predicted.cancelIdleNextPreview()
            }
        }
        if (swipeReference != newMessageReference) keepSwipeTarget(null)
        documentPreparation.keepOnly(newMessageReference) { source ->
            // A drag can settle back on its origin. Current adjacent reads still belong to that page.
            // A pending list reconciliation can change adjacency, including for a retained unread-filter page.
            pagerIdle && newMessageReference == activeMessageReference &&
                currentMessageList?.let { pager?.hasApplied(it.readerMailbox) } == true &&
                (adapter.getMessageReference(position + 1) == source.reference ||
                    adapter.getMessageReference(position - 1) == source.reference) && readerDocumentSource(source.reference) == source
        }
        if (newMessageReference == activeMessageReference) {
            // If the position of current message changes (e.g. because messages were added or removed from the list),
            // we ignore the event.
            return
        }

        messageViewFragment?.cancelPendingReaderStart()
        if (selectedPreparation?.reference != newMessageReference) retireSelectedPreparation()
        activeMessageReference?.let { previous ->
            lastNavigationOffset = ReaderPagerWire.direction(adapter.mailbox.positionOf(previous), position, lastNavigationOffset)
        }
        messageReference = newMessageReference
        activeMessageReference = newMessageReference
        pager?.select(newMessageReference)
        fragmentListener.setActiveMessage(newMessageReference)
        if (isActive) messageViewFragment?.onReaderSelected()
    }

    fun showPreviousMessage() = navigate(-1)
    fun showNextMessage() = navigate(1)

    private fun navigate(direction: Int): Boolean {
        if (!viewStateRestored) return false
        val target = ReaderPagerWire.adjacent(viewPager.currentItem, if (direction > 0) adapter.itemCount else 0, direction)
        if (target < 0) return false
        setActiveMessage(target)
        viewPager.setCurrentItem(target, false)
        return true
    }

    fun onToggleFlagged() {
        messageViewFragment?.onToggleFlagged()
    }

    fun onMove() {
        messageViewFragment?.onMove()
    }

    fun onArchive() {
        messageViewFragment?.onArchive()
    }

    fun onCopy() {
        messageViewFragment?.onCopy()
    }

    fun onToggleRead() {
        messageViewFragment?.onToggleRead()
    }

    fun onForward() {
        messageViewFragment?.onForward()
    }

    fun onReplyAll() {
        messageViewFragment?.onReplyAll()
    }

    fun onReply() {
        messageViewFragment?.onReply()
    }

    fun onDelete() {
        messageViewFragment?.onDelete()
    }

    private class MessageViewContainerAdapter(
        fragment: Fragment,
        private val showAccountIndicator: Boolean,
        private val fragmentIds: MessageReaderFragmentIds,
    ) : FragmentStateAdapter(fragment) {

        var mailbox = MessageReaderMailbox.EMPTY

        override fun getItemCount(): Int = mailbox.pages.size
        override fun getItemId(position: Int): Long = mailbox.itemIdAt(position)
        override fun containsItem(itemId: Long): Boolean = mailbox.containsItem(itemId)

        override fun createFragment(position: Int): Fragment {
            val page = mailbox.pages[position]
            fragmentIds.remember(page)
            return MessageViewFragment.newInstance(page.reference, showAccountIndicator)
        }

        fun getMessageReference(position: Int): MessageReference? = mailbox.referenceAtOrNull(position)

        fun getPage(reference: MessageReference): MessageReaderPage? = mailbox.page(reference)
    }

    interface MessageViewContainerListener {
        fun setActiveMessage(messageReference: MessageReference)
        fun listOwnsPressedDocument(reference: MessageReference): Boolean = false
    }

    companion object {
        private const val VIEW_PAGER_SWIPE_THRESHOLD = 0.4f
        private const val VIEW_PAGER_SWIPE_VELOCITY_THRESHOLD = 3.0f

        private const val STATE_USER_REQUESTED_RICH_BODY = "userRequestedRichBody"
        private const val ARG_PLAIN_REFERENCE = "plainTextReference"
        private const val ARG_REFERENCE = "reference"
        private const val ARG_SHOW_ACCOUNT_INDICATOR = "showAccountIndicator"

        private const val STATE_MESSAGE_REFERENCE = "messageReference"
        private const val STATE_PAGE_ID = "messagePageId"

        fun newInstance(
            reference: MessageReference,
            isShowAccountIndicator: Boolean,
            readableOnly: Boolean = false,
        ): MessageViewContainerFragment {
            return MessageViewContainerFragment().withArguments {
                putString(ARG_REFERENCE, reference.toIdentityString())
                if (readableOnly) putString(ARG_PLAIN_REFERENCE, reference.toIdentityString())
                putBoolean(ARG_SHOW_ACCOUNT_INDICATOR, isShowAccountIndicator)
            }
        }
    }
}

internal fun MessageListItem.isEligibleForReaderSwipeSpare(): Boolean =
    // Flat rows represent one message but report zero instead of a grouped count.
    threadCount in 0..1 && !hasAttachments && !isMessageEncrypted && !isInOutbox &&
        folderId != account.draftsFolderId && !account.isOpenPgpProviderConfigured()

/** Both lookahead and swipe settling may request the same optional sanitized HTML. */
internal class ReaderPagePreparation(private val start: (Source) -> Job) {
    data class Source(val reference: MessageReference, val databaseId: Long, val generation: Long)

    private enum class Event { Retain, Lookahead, Swipe, Select, Retire }
    private val sources = arrayOfNulls<Source>(2)
    private val jobs = arrayOfNulls<Job>(2)
    private var owner = 0
    private var revision = 0L

    fun owns(source: Source) = sources[0] == source || sources[1] == source
    fun ownsLease(source: Source) = sources[0] === source || sources[1] === source
    private inline fun mask(test: (Source) -> Boolean) =
        (if (sources[0]?.let(test) == true) 1 else 0) or (if (sources[1]?.let(test) == true) 2 else 0)

    fun prioritizeSwipeRenderer(source: Source) { step(Event.Retain, mask { it == source }) }

    fun prepareNeighbors(sources: List<Source>, listOwnsDocument: (Source) -> Boolean) {
        if (!step(Event.Retain, mask { it in sources })) return
        for (source in sources) {
            val before = revision
            val external = listOwnsDocument(source)
            if (revision != before || !step(Event.Lookahead, mask { it == source }, source, external)) return
        }
    }

    fun prepare(source: Source, listOwnsDocument: Boolean = false, swipeOwned: Boolean = false) {
        if (!step(Event.Retain, mask { it == source })) return
        step(if (swipeOwned) Event.Swipe else Event.Lookahead, mask { it == source }, source, listOwnsDocument)
    }

    fun keepOnly(reference: MessageReference, keepLookahead: (Source) -> Boolean = { false }) {
        val ticket = revision
        val selected = mask { it.reference == reference }
        val neighbors = mask { candidate ->
            val swipeBit = if (candidate === sources[0]) 4 else 8
            owner and swipeBit == 0 && candidate.reference != reference && keepLookahead(candidate)
        }
        if (ticket == revision) step(Event.Select, selected, neighbors = neighbors)
    }

    fun keepCurrentSource(current: (MessageReference) -> Source?) {
        val ticket = revision
        val valid = mask { current(it.reference) == it }
        if (ticket == revision) step(Event.Retain, valid)
    }

    fun retireSwipe(reference: MessageReference) { step(Event.Retire, mask { it.reference == reference }) }
    fun clear() { step(Event.Retain, 0) }

    // Publish the whole transition before cancellation or a Main.immediate job
    // can re-enter. Equality coalesces requests; identity authorizes completion.
    private fun step(event: Event, matched: Int, source: Source? = null,
        listOwned: Boolean = false, neighbors: Int = 0): Boolean {
        val before = owner
        owner = ReaderPagerWire.prepare(before, event.ordinal, matched, neighbors, listOwned)
        val ticket = ++revision
        val added = owner and before.inv() and 3
        val dropped = before and owner.inv()
        val first = if (dropped and 1 != 0) release(0) else null
        val second = if (dropped and 2 != 0) release(1) else null
        first?.cancel()
        second?.cancel()
        if (added != 0) {
            val index = added - 1
            val lease = checkNotNull(source).copy()
            sources[index] = lease
            val job = try { start(lease) } catch (error: Throwable) {
                if (sources[index] === lease) step(Event.Retain, mask { it !== lease })
                throw error
            }
            if (sources[index] === lease) jobs[index] = job else job.cancel()
        }
        return ticket == revision
    }

    private fun release(index: Int): Job? {
        sources[index] = null
        return jobs[index].also { jobs[index] = null }
    }
}

/**
 * Reduces the sensitivity of horizontal drag gestures.
 *
 * This is a workaround for the issue where ViewPager2 triggers a swipe when the user is scrolling vertically in
 * a WebView. By increasing the swipe threshold and swipe velocity threshold, we can make it harder for the
 * ViewPager2 to trigger a swipe.
 *
 * Note: This is a hack that relies on the internal implementation of ViewPager2, which uses a RecyclerView.
 * This might break in future versions of ViewPager2.
 *
 * @see <a href="https://issuetracker.google.com/issues/123006042">Issue 123006042</a>
 */
private fun RecyclerView.reduceHorizontalDragSensitivity(
    viewPager: ViewPager2,
    threshold: Float,
    velocityThreshold: Float,
) {
    val itemTouchHelper = ItemTouchHelper(
        object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                return false
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                when (direction) {
                    ItemTouchHelper.LEFT -> viewPager.currentItem += 1
                    ItemTouchHelper.RIGHT -> viewPager.currentItem -= 1
                }
            }

            override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float {
                return threshold
            }

            override fun getSwipeVelocityThreshold(defaultValue: Float): Float {
                return velocityThreshold
            }
        },
    )
    itemTouchHelper.attachToRecyclerView(this)
}

internal fun readerReadySnapDuration(dx: Int, width: Int, velocity: Int, animationScale: Float): Int? =
    ReaderPagerWire.duration(dx, width, velocity, animationScale).takeIf { it > 0 }
