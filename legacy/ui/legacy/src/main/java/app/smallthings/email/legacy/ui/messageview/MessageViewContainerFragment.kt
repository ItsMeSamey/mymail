package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.MenuHost
import androidx.fragment.app.Fragment
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.activity.SelectedReaderPreparation
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.prepareWebViewProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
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
                documentPreparation.clear()
                retireSelectedPreparation()
            }
            (requireActivity() as MenuHost).invalidateMenu()
        }

    private var showAccountIndicator: Boolean = true

    lateinit var messageReference: MessageReference
        private set

    private var initialRead: Pair<MessageReference, InitialRead>? = null
    private val documentPreparation = ReaderPagePreparation { reference ->
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            loaderFactory.prepareLocalReaderDocument(reference)
        }
    }
    private var tracedSelection: Pair<MessageReference, ReaderOpenQaTrace.Trace>? = null

    internal fun traceFor(reference: MessageReference): ReaderOpenQaTrace.Trace? =
        tracedSelection?.takeIf { it.first == reference }?.second
    private val loaderFactory by lazy { GlobalContext.get().get<MessageLoaderHelperFactory>() }
    private var selectedPreparation: Pair<MessageReference, SelectedReaderPreparation>? = null
    private var selectedPreparationJob: Job? = null

    /** Start the selected disk read in parallel with mounting the pager. Flag changes stay in the active page. */
    fun startSelectedMessageLoad(reference: MessageReference) {
        retireSelectedPreparation()
        val preparation = SelectedReaderPreparation()
        selectedPreparation = reference to preparation
        val trace = ReaderOpenQaTrace.takeSelection()
        tracedSelection = trace?.let { reference to it }
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val read = MessageLoaderHelperFactory.createSelectedReaderRead(
            reference, generation, preparation, trace,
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
                loaderFactory.prepareSelectedReaderHtml(reference, generation, preparation, trace)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional preparation is independent of the authoritative read.
            }
        }.also { it.invokeOnCompletion { preparation.close() } }
    }

    private fun retireSelectedPreparation() {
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

    internal fun prepareNextInFolder(reference: MessageReference) {
        if (!isActive || messageReference != reference || viewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        val next = adapter.getMessageReference(viewPager.currentItem + 1) ?: return
        if (next.accountId == reference.accountId && next.folderId == reference.folderId) documentPreparation.prepare(next)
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
    private lateinit var pager: MessageReaderPager
    private val messageListObserver = Observer<MessageListInfo> { info ->
        pager.submit(info.readerMailbox)
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().forEach { child ->
            if (child.view != null) child.refreshLoadingHeader(info)
        }
    }

    internal val currentMessageList: MessageListInfo?
        get() = listViewModel?.getMessageListLiveData()?.value

    private lateinit var fragmentListener: MessageViewContainerListener
    private lateinit var viewPager: ViewPager2
    private lateinit var adapter: MessageViewContainerAdapter

    private val messageViewFragment: MessageViewFragment?
        get() {
            if (!isResumed) return null
            val itemId = adapter.getPage(messageReference)?.itemId ?: return null

            // FragmentStateAdapter identifies each page by its stable item ID.
            return childFragmentManager.findFragmentByTag("f$itemId") as? MessageViewFragment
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
        adapter = MessageViewContainerAdapter(this, showAccountIndicator, fragmentIds)

        val resources = inflater.context.resources
        val pageMargin = resources.getDimension(R.dimen.message_view_pager_page_margin).toInt()

        viewPager = view.findViewById(R.id.message_viewpager)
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
            if (state == ViewPager2.SCROLL_STATE_IDLE) setActiveMessage(viewPager.currentItem)
            pager.setScrolling(state != ViewPager2.SCROLL_STATE_IDLE)
        }

        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (!isActive || replacingPages || !viewStateRestored || positionOffsetPixels <= 0 ||
                viewPager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) return
            val selected = adapter.mailbox.positionOf(messageReference)
            val target = readerDragTarget(selected, position) ?: return
            if (target == lastDragTarget) return
            lastDragTarget = target
            prepareSwipeTarget(target)
        }

        override fun onPageSelected(position: Int) {
            if (!viewStateRestored || replacingPages || position != viewPager.currentItem) return
            when (viewPager.scrollState) {
                ViewPager2.SCROLL_STATE_IDLE -> setActiveMessage(position)
                ViewPager2.SCROLL_STATE_SETTLING -> prepareSwipeTarget(position)
            }
        }
    }

    private fun prepareSwipeTarget(position: Int) {
        val page = adapter.mailbox.pages.getOrNull(position) ?: return
        if (!isActive || page.reference == messageReference ||
            page.reference.accountId != messageReference.accountId || page.reference.folderId != messageReference.folderId
        ) {
            documentPreparation.clear()
            return
        }
        val child = childFragmentManager.findFragmentByTag("f${page.itemId}") as? MessageViewFragment
        if (child?.readerLoadStarted == true) documentPreparation.clear() else documentPreparation.prepare(page.reference)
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
        documentPreparation.clear()
        retireSelectedPreparation()
        super.onStop()
    }

    override fun onDestroyView() {
        documentPreparation.clear()
        retireSelectedPreparation()
        if (viewStateRestored) pager.close()
        viewStateRestored = false
        restoredPage = adapter.getPage(messageReference) ?: restoredPage
        viewPager.unregisterOnPageChangeCallback(pageChangeCallback)
        viewPager.adapter = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MESSAGE_REFERENCE, messageReference.toIdentityString())
        val page = (if (::adapter.isInitialized) adapter.getPage(messageReference) else null) ?: restoredPage
        page?.let { outState.putLong(STATE_PAGE_ID, it.itemId) }
    }

    fun setViewModel(viewModel: MessageListViewModel) {
        if (listViewModel === viewModel) return
        listViewModel?.getMessageListLiveData()?.removeObserver(messageListObserver)
        listViewModel = viewModel
        if (viewStateRestored) observeMessageList()
    }

    private fun observeMessageList() {
        val liveData = listViewModel?.getMessageListLiveData()
        pager.submit(liveData?.value?.readerMailbox ?: MessageReaderMailbox.EMPTY)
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
        setActiveMessage(position)
        initialTrace?.mark("pager-initial-publication-complete")
    }

    private fun setActiveMessage(position: Int) {
        val newMessageReference = adapter.getMessageReference(position) ?: return
        documentPreparation.keepOnly(newMessageReference)
        if (newMessageReference == activeMessageReference) {
            // If the position of current message changes (e.g. because messages were added or removed from the list),
            // we ignore the event.
            return
        }

        if (selectedPreparation?.first != newMessageReference) retireSelectedPreparation()
        messageReference = newMessageReference
        activeMessageReference = newMessageReference
        pager.select(newMessageReference)
        fragmentListener.setActiveMessage(newMessageReference)
        if (isActive) messageViewFragment?.onReaderSelected()
    }

    fun showPreviousMessage(): Boolean {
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

/** Both lookahead and swipe settling may request the same optional sanitized HTML. */
internal class ReaderPagePreparation(private val start: (MessageReference) -> Job) {
    private var pending: Pair<MessageReference, Job>? = null

    fun prepare(reference: MessageReference) {
        if (pending?.first == reference) return
        clear()
        pending = reference to start(reference)
    }

    fun keepOnly(reference: MessageReference) {
        if (pending?.first != reference) clear()
    }

    fun clear() {
        pending?.second?.cancel()
        pending = null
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
