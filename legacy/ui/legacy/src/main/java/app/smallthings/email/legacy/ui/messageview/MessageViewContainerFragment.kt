package app.smallthings.email.legacy.ui.messageview

import kotlinx.coroutines.Deferred
import android.content.Context
import android.os.Bundle
import android.view.InputDevice
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.MenuHost
import androidx.fragment.app.Fragment
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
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
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.prepareWebViewProvider
import app.smallthings.email.legacy.ui.R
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
            if (value) {
                messageViewFragment?.onReaderSelected()
            } else {
                tracedSelection?.second?.handlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
                retirePagerQa()
                interruptIdleNextPreview(keepSubmitted = false)
                keepSwipeTarget(null)
                documentPreparation.clear()
                preparedImagePolicy = null
                if (isAdded) {
                    childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
                        .forEach { child ->
                            child.retirePendingImagePolicy()
                            child.pauseSelectedFrame()
                        }
                }
                retireSelectedPreparation()
            }
            (requireActivity() as MenuHost).invalidateMenu()
        }

    private var showAccountIndicator: Boolean = true

    lateinit var messageReference: MessageReference
        private set

    private var initialRead: Pair<MessageReference, InitialRead>? = null
    private var preparedImagePolicy: PreparedReaderImagePolicy? = null
    private val documentPreparation = ReaderPagePreparation { source ->
        viewLifecycleOwner.lifecycleScope.launch {
            var policy: PreparedReaderImagePolicy? = null
            val cacheForQa = swipePreparationForQa(source.reference)
                ?.takeIf { source.generation == ReaderHtmlCache.shared.currentGeneration() }
                ?.beginCache()
            try {
                val prepared = loaderFactory.prepareLocalReaderDocument(source.reference, source.generation, source.databaseId) {
                    policy = it
                }
                cacheForQa?.status = if (prepared != null) ReaderSwipePreparationQa.Cache.PREPARED
                else ReaderSwipePreparationQa.Cache.DECLINED
                if (this.isActive) policy?.let(::publishOwnedPreparedImagePolicy)
            } finally {
                if (cacheForQa != null && !coroutineContext.isActive) cacheForQa.status = ReaderSwipePreparationQa.Cache.CANCELLED
            }
        }
    }
    private var tracedSelection: Pair<MessageReference, ReaderOpenQaTrace.Trace>? = null
    private var pagerQa: ReaderPagerQaTiming? = null
    private var ownsPagerQaTarget: (() -> Boolean)? = null

    internal fun armPagerQa(timing: ReaderPagerQaTiming): Boolean {
        val root = view as? TouchInterceptView ?: return false
        val selected = messageViewFragment ?: return false
        if (pagerQa != null || !ownsPagerQaWindow(root, timing) || !selected.bodyPresented ||
            viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE || viewPager.isFakeDragging ||
            swipeReference != null || !timing.expectsSource(messageReference)
        ) return false
        val ownerAdapter = adapter
        val sourceIndex = viewPager.currentItem
        val sourcePage = ownerAdapter.getPage(messageReference) ?: return false
        if (ownerAdapter.getMessageReference(sourceIndex) != sourcePage.reference) return false
        val targetIndex = if (timing.expectsTarget(ownerAdapter.getMessageReference(sourceIndex - 1))) sourceIndex - 1
        else sourceIndex + 1
        val targetReference = ownerAdapter.getMessageReference(targetIndex) ?: return false
        if (!timing.expectsTarget(targetReference)) return false
        val targetPage = ownerAdapter.getPage(targetReference) ?: return false
        fun ownsPair() = ownsPagerQaWindow(root, timing) && mountedAdapter === ownerAdapter &&
            ownerAdapter.getPage(sourcePage.reference) === sourcePage && ownerAdapter.getPage(targetReference) === targetPage &&
            ownerAdapter.getMessageReference(sourceIndex) == sourcePage.reference &&
            ownerAdapter.getMessageReference(targetIndex) == targetReference
        timing.preparation.forecast = idleNextPage?.takeIf { it.ownsSwipeReference(targetReference) }?.idleForecastForQa()
            ?: ReaderSwipePreparationQa.Forecast.NONE
        timing.preparation.cacheAtArm = documentPreparation.statusForQa(readerDocumentSource(targetReference))
        pagerQa = timing
        ownsPagerQaTarget = {
            pagerQa === timing && ownsPair() && messageReference == targetReference &&
                viewPager.currentItem == targetIndex && viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        }
        var downTime = -1L
        var pointer = -1
        root.onPagerQaTouch = touch@{ event, handled, hitBody ->
            val confirmingProvisionalTarget = event.actionMasked == MotionEvent.ACTION_UP && handled != null &&
                timing.awaitingUpConfirmation && ownsPagerQaStatus(timing)
            if (!ownsPair() || (!timing.expectsSource(messageReference) && !confirmingProvisionalTarget) ||
                viewPager.isFakeDragging
            ) {
                timing.fail(ReaderPagerQaTiming.Failure.INTERRUPTED)
                return@touch
            }
            if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) || event.pointerCount != 1 ||
                event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
            ) {
                timing.fail(ReaderPagerQaTiming.Failure.UP_UNOWNED)
                return@touch
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN && handled == null &&
                hitBody && selected.bodyPresented && downTime < 0) {
                downTime = event.downTime
                pointer = event.getPointerId(0)
                timing.touchDown()
                return@touch
            }
            if (event.downTime != downTime || event.getPointerId(0) != pointer) {
                timing.fail(ReaderPagerQaTiming.Failure.UP_UNOWNED)
                return@touch
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (handled == null) timing.fail(ReaderPagerQaTiming.Failure.UP_UNOWNED)
                else timing.downReturned(handled)
                MotionEvent.ACTION_UP -> if (handled == null) timing.dispatchingUp(System.nanoTime())
                else {
                    timing.touchUp(handled, System.nanoTime())
                    val child = childFragmentManager.findFragmentByTag("f${targetPage.itemId}") as? MessageViewFragment
                    timing.preparation.noteUp(
                        child?.rendererAtUpForQa(root.windowToken) ?: ReaderSwipePreparationQa.Renderer.NONE,
                    )
                    root.onPagerQaTouch = null
                }
                else -> timing.fail(ReaderPagerQaTiming.Failure.UP_UNOWNED)
            }
        }
        return true
    }

    private fun ownsPagerQaWindow(root: TouchInterceptView, timing: ReaderPagerQaTiming): Boolean =
        isActive && isResumed && viewStateRestored && !replacingPages && view === root &&
            root.isAttachedToWindow && root.hasWindowFocus() && timing.ownsWindow(root.windowToken) &&
            mountedPagerView?.let { it.isUserInputEnabled && !it.isFakeDragging } == true

    internal fun swipePreparationForQa(reference: MessageReference): ReaderSwipePreparationQa? =
        pagerQa?.preparationForTarget(reference, view?.windowToken)

    internal fun ownsPagerQaStatus(timing: ReaderPagerQaTiming) =
        pagerQa === timing && ownsPagerQaTarget?.invoke() == true

    internal fun retirePagerQa(timing: ReaderPagerQaTiming? = pagerQa) {
        if (timing == null || pagerQa !== timing) return
        pagerQa = null
        ownsPagerQaTarget = null
        (view as? TouchInterceptView)?.onPagerQaTouch = null
        timing.fail(ReaderPagerQaTiming.Failure.INTERRUPTED)
    }

    private fun tracePagerQaSelection(reference: MessageReference) {
        val timing = pagerQa ?: return
        if (!timing.awaitingUpConfirmation) (view as? TouchInterceptView)?.onPagerQaTouch = null
        if (timing.selectedTiming != null) {
            timing.fail(ReaderPagerQaTiming.Failure.WRONG_SELECTION)
            ownsPagerQaTarget = null
            return
        }
        if (messageViewFragment?.readerLoadStarted == true) {
            timing.fail(ReaderPagerQaTiming.Failure.TARGET_ALREADY_STARTED)
            return
        }
        val selected = timing.select(reference, System.nanoTime()) { ownsPagerQaStatus(timing) } ?: return
        val trace = ReaderOpenQaTrace.handlerTrace(selected)
        if (trace == null) timing.fail(ReaderPagerQaTiming.Failure.TRACE_UNAVAILABLE)
        else tracedSelection = reference to trace
    }

    internal fun traceFor(reference: MessageReference): ReaderOpenQaTrace.Trace? =
        tracedSelection?.takeIf { it.first == reference }?.second

    internal fun traceForAdjacentInflation(reference: MessageReference): ReaderOpenQaTrace.Trace? {
        val selected = tracedSelection?.takeIf { it.second.hasPhaseObserver } ?: return null
        if (!isActive || mountedAdapter == null || mountedPagerView == null) return null
        val index = viewPager.currentItem
        if (adapter.getMessageReference(index) != selected.first) return null
        return selected.second.takeIf {
            adapter.getMessageReference(index - 1) == reference || adapter.getMessageReference(index + 1) == reference
        }
    }

    private val loaderFactory by lazy { GlobalContext.get().get<MessageLoaderHelperFactory>() }
    private var selectedPreparation: Pair<MessageReference, SelectedReaderPreparation>? = null
    private var selectedPreparationJob: Job? = null
    private var pressedDocumentJob: Job? = null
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
        startSelectedMessageLoad(reference, pressedDocument, handlerTrace = null)

    internal fun startSelectedMessageLoad(
        reference: MessageReference, pressedDocument: Deferred<Long?>?, handlerTrace: ReaderOpenQaTrace.Trace?,
    ) {
        retireSelectedPreparation()
        pressedDocumentJob = pressedDocument
        val preparation = SelectedReaderPreparation()
        selectedPreparation = reference to preparation
        val trace = handlerTrace ?: ReaderOpenQaTrace.takeSelection()
        tracedSelection = trace?.let { reference to it }
        val phaseTrace = trace?.takeIf { it.hasPhaseObserver }
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val read = MessageLoaderHelperFactory.createSelectedReaderRead(
            reference, generation, preparation, phaseTrace,
        ) {
            MessagingController.getInstance().loadMessage(reference.accountId, reference.folderId, reference.uid)
        }
        initialRead = reference to read
        selectedPreparationJob = lifecycleScope.launch(Dispatchers.IO) {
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
            try {
                // Only the optional worker joins the gesture's bounded source. The authoritative
                // InitialRead is already published to the page and never waits on this job.
                val alreadyPrepared = try {
                    pressedDocument?.await() == generation
                } catch (_: CancellationException) {
                    ensureActive()
                    false
                }
                if (!alreadyPrepared) loaderFactory.prepareSelectedReaderHtml(reference, generation, preparation, phaseTrace)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional preparation is independent of the authoritative read.
            }
        }.also { it.invokeOnCompletion { preparation.close() } }
    }

    private fun retireSelectedPreparation() {
        releasePressedRenderer()
        pressedDocumentJob?.cancel()
        pressedDocumentJob = null
        selectedPreparation?.second?.close()
        selectedPreparation = null
        selectedPreparationJob?.cancel()
        selectedPreparationJob = null
    }

    internal fun takeInitialRead(reference: MessageReference): InitialRead? {
        val pending = initialRead ?: return null
        if (pending.first != reference) return null
        initialRead = null
        return pending.second
    }

    internal fun ownsReaderDocument(reference: MessageReference): Boolean =
        isActive && (messageReference == reference || readerDocumentSource(reference)?.let(documentPreparation::owns) == true)

    private fun readerDocumentSource(reference: MessageReference): ReaderPagePreparation.Source? {
        val info = currentMessageList ?: return null
        val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(reference)) ?: return null
        if (row.messageReference != reference) return null
        return ReaderPagePreparation.Source(reference, row.databaseId, ReaderHtmlCache.shared.currentGeneration())
    }

    private fun preparePageDocument(source: ReaderPagePreparation.Source, swipeOwned: Boolean = false) {
        documentPreparation.prepare(source, fragmentListener.listOwnsPressedDocument(source.reference), swipeOwned)
    }

    internal fun bindPreparedImagePolicy(reference: MessageReference, page: MessageViewFragment) {
        preparedImagePolicy?.takeIf { it.reference == reference }?.let(page::bindPendingImagePolicy)
    }

    private fun publishOwnedPreparedImagePolicy(policy: PreparedReaderImagePolicy) {
        val source = ReaderPagePreparation.Source(policy.reference, policy.databaseId, policy.generation)
        if (documentPreparation.owns(source)) publishPreparedImagePolicy(policy)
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
        val children = childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
        if (children.any { it.holdsSwipeRenderer }) return false
        val position = adapter.mailbox.positionOf(messageReference)
        if (position < 0) return false
        return listOf(position - 1, position + 1).any { index ->
            val page = adapter.mailbox.pages.getOrNull(index) ?: return@any false
            val ref = page.reference
            if (ref.accountId != messageReference.accountId || ref.folderId != messageReference.folderId ||
                children.any { it.ownsSwipeReference(ref) && it.readerLoadStarted }) return@any false
            val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(ref)) ?: return@any false
            row.messageReference == ref && row.isEligibleForReaderSwipeSpare()
        }
    }

    // List publications carry no body revision. Only the opportunity to read B again may survive.
    private data class PreviewOffer(
        val selected: MessageReaderPage,
        val next: MessageReaderPage,
        val row: MessageListItem,
        val selectedDatabaseId: Long?,
        val threaded: Boolean,
        val generation: Long,
    ) {
        fun matches(info: MessageListInfo): Boolean {
            if (info.showingThreadedList != threaded || ReaderHtmlCache.shared.currentGeneration() != generation) return false
            val a = info.readerMailbox.positionOf(selected.reference)
            val b = info.readerMailbox.positionOf(next.reference)
            // A just-read selected row may have left the unread filter and remain at pager position zero.
            if (!(a == 0 && b == 1 || a == -1 && b == 0)) return false
            if (a == -1 && info.messageListItems[b].uniqueId == selected.itemId) return false
            if (a >= 0) {
                val selectedRow = info.messageListItems[a]
                if (selectedRow.databaseId != selectedDatabaseId || selectedRow.account !== row.account) return false
            }
            val nextRow = info.messageListItems[b]
            return nextRow.account === row.account && nextRow == row && nextRow.isEligibleForReaderSwipeSpare()
        }
    }

    private var previewOffer: PreviewOffer? = null
    private var cancelPreviewReset: (() -> Unit)? = null

    private fun forgetPreviewOffer() {
        cancelPreviewReset?.invoke()
        cancelPreviewReset = null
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

    internal fun requestIdleNextPreview() {
        val root = view ?: return
        if (pendingPreviewLayout != null || idleNextPage != null || !readyForIdleNext(requireLayout = false)) return
        val selected = messageViewFragment ?: return
        val entry = adapter.mailbox.pages.getOrNull(1) ?: return
        fun offer(): Boolean {
            if (view !== root || messageViewFragment !== selected || adapter.mailbox.pages.getOrNull(1) !== entry ||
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
        forgetPreviewOffer()
        currentMessageList?.let { info ->
            val selected = adapter.mailbox.pages.firstOrNull() ?: return@let
            val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(entry.reference)) ?: return@let
            val selectedId = info.messageListItems.getOrNull(info.readerMailbox.positionOf(selected.reference))?.databaseId
            previewOffer = PreviewOffer(selected, entry, row, selectedId, info.showingThreadedList, ReaderHtmlCache.shared.currentGeneration())
        }
        idleNextPage = child
        val started = child.startIdleNextPreview(onDecline = {
            if (idleNextPage === child) takeIdleNextPage()
        }) { allowGesture ->
            idleNextPage === child && readyForIdleNext(allowGesture) && adapter.mailbox.pages.getOrNull(1) === entry &&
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
            messageViewFragment?.bodyPresented != true || viewPager.currentItem != 0 ||
            adapter.getMessageReference(0) != messageReference || (!allowGesture && viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE)) return false
        val next = adapter.getMessageReference(1) ?: return false
        if (next.accountId != messageReference.accountId || next.folderId != messageReference.folderId) return false
        val scroll = readerSwipeScroll ?: return false
        if (!scroll.isShown || (requireLayout && (!scroll.isLaidOut || scroll.isLayoutRequested)) || scroll.scrollX != 0 || scroll.scrollY != 0) return false
        return (activity as? app.smallthings.email.legacy.activity.MessageHomeActivity)?.permitsIdleNextPreview(this, allowGesture, requireLayout) == true
    }

    internal fun retireIdlePreviewOnOwnerLoss() {
        interruptIdleNextPreview(keepSubmitted = false)
        if (isAdded) childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
            .forEach { it.cancelClaimedIdlePreview() }
    }

    internal fun interruptIdleNextPreview(keepSubmitted: Boolean) {
        forgetPreviewOffer()
        cancelPreviewLayout()
        val page = idleNextPage ?: return
        val qa = swipePreparationForQa(page.messageReference)
        if (keepSubmitted && page.hasSubmittedIdleNext()) {
            qa?.forecastExit = ReaderSwipePreparationQa.ForecastExit.PRESERVED
            return
        }
        qa?.forecastExit = ReaderSwipePreparationQa.ForecastExit.CANCELLED
        takeIdleNextPage()
        page.cancelIdleNextPreview()
    }

    internal fun prepareNextInFolder(reference: MessageReference) {
        if (!isActive || !viewStateRestored || messageReference != reference || viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        // Mount each adjacent native shell after the first selected body draw. The selected loader
        // remains the only owner of crypto, downloads, WebView dispatch and mark-as-read.
        if (viewPager.offscreenPageLimit != 1) viewPager.offscreenPageLimit = 1
        (activity as? app.smallthings.email.legacy.activity.MessageHomeActivity)?.requestReaderSwipeSpare(this)
        val next = adapter.getMessageReference(viewPager.currentItem + 1) ?: return
        if (next.accountId == reference.accountId && next.folderId == reference.folderId) {
            readerDocumentSource(next)?.let { preparePageDocument(it) }
        }
    }

    override fun onDestroy() {
        retireSelectedPreparation()
        initialRead?.second?.cancel(false)
        initialRead = null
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
        val pool = ReaderWebViewPool.from(root.context) ?: return
        fun stillOwnsOffer() = view === root && previous.generation == ReaderHtmlCache.shared.currentGeneration() &&
            readyForIdleNext(requireLayout = false) &&
            adapter.mailbox.pages.getOrNull(0) == previous.selected && adapter.mailbox.pages.getOrNull(1) == previous.next
        if (!stillOwnsOffer()) return
        if (pool.hasReady) {
            requestIdleNextPreview()
        } else {
            cancelPreviewReset = pool.afterPendingReset {
                forgetPreviewOffer()
                if (pool.hasReady && stillOwnsOffer()) requestIdleNextPreview()
            }
            if (cancelPreviewReset != null) previewOffer = previous
        }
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
        prepareWebViewProvider(context)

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
                if (selected >= 0) {
                    pagerQa?.horizontalIntent(adapter.getMessageReference(selected + direction))
                    prepareSwipeTarget(selected + direction)
                }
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

        return view
    }

    private val pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
        private var lastDragTarget = RecyclerView.NO_POSITION

        override fun onPageScrollStateChanged(state: Int) {
            lastDragTarget = RecyclerView.NO_POSITION
            if (replacingPages || !viewStateRestored) return
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                pagerQa?.let {
                    if (viewPager.isFakeDragging) it.fail(ReaderPagerQaTiming.Failure.NOT_A_QUALIFIED_DRAG)
                    else it.dragStarted()
                }
            }
            if (state == ViewPager2.SCROLL_STATE_SETTLING) pagerQa?.settlingStarted()
            if (state == ViewPager2.SCROLL_STATE_IDLE) setActiveMessage(viewPager.currentItem)
            pager?.setScrolling(state != ViewPager2.SCROLL_STATE_IDLE)
        }

        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (!isActive || replacingPages || !viewStateRestored || positionOffsetPixels <= 0 ||
                viewPager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) return
            val selected = adapter.mailbox.positionOf(messageReference)
            val target = readerDragTarget(selected, position) ?: return
            pagerQa?.let { timing ->
                val progress = if (target > selected) positionOffset else 1f - positionOffset
                timing.dragProgress(adapter.getMessageReference(target), progress)
            }
            if (target == lastDragTarget) return
            lastDragTarget = target
            prepareSwipeTarget(target)
        }

        override fun onPageSelected(position: Int) {
            if (!viewStateRestored || replacingPages || position != viewPager.currentItem) return
            when (viewPager.scrollState) {
                ViewPager2.SCROLL_STATE_IDLE -> setActiveMessage(position)
                ViewPager2.SCROLL_STATE_SETTLING -> {
                    pagerQa?.settlingTarget(adapter.getMessageReference(position))
                    prepareSwipeTarget(position)
                }
            }
        }
    }

    private var swipeReference: MessageReference? = null

    internal fun isSwipeTarget(reference: MessageReference) = isActive && swipeReference == reference

    private fun keepSwipeTarget(reference: MessageReference?) {
        if (swipeReference == reference) return
        val old = swipeReference
        swipeReference = reference
        old?.let(documentPreparation::retireSwipe)
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
            .firstOrNull { it.view != null && it.ownsSwipeReference(old) }?.retireSwipeDocument()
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
        keepSwipeTarget(page.reference)
        val qa = swipePreparationForQa(page.reference)
        if (qa != null && qa.path == ReaderSwipePreparationQa.Path.NONE) qa.path = ReaderSwipePreparationQa.Path.TARGETED
        val prediction = takeIdleNextPage()
        if (prediction != null) {
            val claimed = prediction.claimIdleNextPreview(page.reference) { readyForIdleNext(allowGesture = true) }
            if (qa != null && prediction.ownsSwipeReference(page.reference)) {
                qa.forecastExit = if (claimed) ReaderSwipePreparationQa.ForecastExit.CLAIMED
                else ReaderSwipePreparationQa.ForecastExit.DECLINED
                if (claimed) qa.path = ReaderSwipePreparationQa.Path.CLAIMED_FORECAST
            }
            if (!claimed) prediction.cancelIdleNextPreview()
        }
        val child = childFragmentManager.findFragmentByTag("f${page.itemId}") as? MessageViewFragment
        child?.revalidatePendingImagePolicy()
        if (child?.prepareSwipeDocument() == true || child?.readerLoadStarted == true) return
        readerDocumentSource(page.reference)?.let { preparePageDocument(it, swipeOwned = true) }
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
        retirePagerQa()
        interruptIdleNextPreview(keepSubmitted = false)
        keepSwipeTarget(null)
        documentPreparation.clear()
        preparedImagePolicy = null
        retireSelectedPreparation()
        super.onStop()
    }

    override fun onDestroyView() {
        retirePagerQa()
        tracedSelection?.second?.handlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
        interruptIdleNextPreview(keepSubmitted = false)
        keepSwipeTarget(null)
        documentPreparation.clear()
        preparedImagePolicy = null
        retireSelectedPreparation()
        pager?.close()
        pager = null
        viewStateRestored = false
        restoredPage = adapter.getPage(messageReference) ?: restoredPage
        (viewPager.parent as? TouchInterceptView)?.apply {
            onHorizontalIntent = null
            onHorizontalEnd = null
        }
        viewPager.unregisterOnPageChangeCallback(pageChangeCallback)
        viewPager.adapter = null
        mountedAdapter = null
        mountedPagerView = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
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
        val initialTrace = traceFor(messageReference)?.takeIf { it.hasPhaseObserver && viewPager.adapter == null }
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
        setActiveMessage(position)
        if (messageViewFragment?.bodyPresented == true) {
            (activity as? app.smallthings.email.legacy.activity.MessageHomeActivity)?.requestReaderSwipeSpare(this)
        }
        initialTrace?.mark("pager-initial-publication-complete")
    }

    private fun setActiveMessage(position: Int) {
        val newMessageReference = adapter.getMessageReference(position) ?: return
        if (newMessageReference != activeMessageReference) {
            val predicted = takeIdleNextPage()
            if (predicted != null && !predicted.claimIdleNextPreview(newMessageReference, mayReveal = null)) {
                predicted.cancelIdleNextPreview()
            }
        }
        if (swipeReference != newMessageReference) keepSwipeTarget(null)
        documentPreparation.keepOnly(newMessageReference)
        if (newMessageReference == activeMessageReference) {
            // If the position of current message changes (e.g. because messages were added or removed from the list),
            // we ignore the event.
            return
        }

        if (tracedSelection?.first != newMessageReference) {
            tracedSelection?.second?.handlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.ROUTE_REPLACED)
        }
        messageViewFragment?.cancelPendingReaderStart()
        if (selectedPreparation?.first != newMessageReference) retireSelectedPreparation()
        messageReference = newMessageReference
        activeMessageReference = newMessageReference
        tracePagerQaSelection(newMessageReference)
        pager?.select(newMessageReference)
        fragmentListener.setActiveMessage(newMessageReference)
        if (isActive) messageViewFragment?.onReaderSelected()
    }

    fun showPreviousMessage(): Boolean {
        if (!viewStateRestored) return false
        val newPosition = viewPager.currentItem - 1
        return if (newPosition >= 0) {
            setActiveMessage(newPosition)
            viewPager.setCurrentItem(newPosition, false)
            true
        } else {
            false
        }
    }

    fun showNextMessage(): Boolean {
        if (!viewStateRestored) return false
        val newPosition = viewPager.currentItem + 1
        return if (newPosition < adapter.itemCount) {
            setActiveMessage(newPosition)
            viewPager.setCurrentItem(newPosition, false)
            true
        } else {
            false
        }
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
        override fun getItemId(position: Int): Long = mailbox.pages[position].itemId
        override fun containsItem(itemId: Long): Boolean = mailbox.containsItem(itemId)

        override fun createFragment(position: Int): Fragment {
            val page = mailbox.pages[position]
            fragmentIds.remember(page)
            return MessageViewFragment.newInstance(page.reference, showAccountIndicator)
        }

        fun getMessageReference(position: Int): MessageReference? = mailbox.pages.getOrNull(position)?.reference

        fun getPage(reference: MessageReference): MessageReaderPage? = mailbox.page(reference)
    }

    interface MessageViewContainerListener {
        fun setActiveMessage(messageReference: MessageReference)
        fun listOwnsPressedDocument(reference: MessageReference): Boolean = false
    }

    companion object {
        private const val VIEW_PAGER_SWIPE_THRESHOLD = 0.4f
        private const val VIEW_PAGER_SWIPE_VELOCITY_THRESHOLD = 3.0f

        private const val ARG_REFERENCE = "reference"
        private const val ARG_SHOW_ACCOUNT_INDICATOR = "showAccountIndicator"

        private const val STATE_MESSAGE_REFERENCE = "messageReference"
        private const val STATE_PAGE_ID = "messagePageId"

        fun newInstance(
            reference: MessageReference,
            isShowAccountIndicator: Boolean,
        ): MessageViewContainerFragment {
            return MessageViewContainerFragment().withArguments {
                putString(ARG_REFERENCE, reference.toIdentityString())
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

    private class Pending(val source: Source, val job: Job, var swipeOwned: Boolean)
    private var pending: Pending? = null

    fun owns(source: Source): Boolean = pending?.source == source

    internal fun statusForQa(source: Source?): ReaderSwipePreparationQa.Cache {
        val current = pending?.takeIf { it.source == source } ?: return ReaderSwipePreparationQa.Cache.NONE
        val completed = current.job.isCompleted
        return when {
            current.job.isCancelled -> ReaderSwipePreparationQa.Cache.CANCELLED
            completed -> ReaderSwipePreparationQa.Cache.PREEXISTING_COMPLETE
            else -> ReaderSwipePreparationQa.Cache.PREEXISTING_PENDING
        }
    }

    fun prioritizeSwipeRenderer(source: Source) {
        // Passive admission is narrower than advisory preparation. Keep useful work for the same source.
        if (!owns(source)) clear()
    }

    fun prepare(source: Source, listOwnsDocument: Boolean = false, swipeOwned: Boolean = false) {
        val previous = pending
        if (previous?.source == source) {
            if (!swipeOwned) previous.swipeOwned = false
            return
        }
        clear()
        if (!listOwnsDocument) pending = Pending(source, start(source), swipeOwned)
    }

    fun keepOnly(reference: MessageReference) {
        val previous = pending ?: return
        if (previous.source.reference == reference) previous.swipeOwned = false else clear()
    }

    fun keepCurrentSource(current: (MessageReference) -> Source?) {
        val previous = pending ?: return
        if (current(previous.source.reference) != previous.source) clear()
    }

    fun retireSwipe(reference: MessageReference) {
        val previous = pending ?: return
        if (previous.swipeOwned && previous.source.reference == reference) clear()
    }

    fun clear() {
        val previous = pending
        pending = null
        previous?.job?.cancel()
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
