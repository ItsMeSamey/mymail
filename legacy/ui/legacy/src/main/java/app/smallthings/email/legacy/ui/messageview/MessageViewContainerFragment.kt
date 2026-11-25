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
            if (value) messageViewFragment?.onReaderSelected() else retireSelectedPreparation()
            (requireActivity() as MenuHost).invalidateMenu()
        }

    private var showAccountIndicator: Boolean = true

    lateinit var messageReference: MessageReference
        private set

    private var initialRead: Pair<MessageReference, InitialRead>? = null
    private val loaderFactory by lazy { GlobalContext.get().get<MessageLoaderHelperFactory>() }
    private var selectedPreparation: Pair<MessageReference, SelectedReaderPreparation>? = null
    private var selectedPreparationJob: Job? = null

    /** Start the selected disk read in parallel with mounting the pager. Flag changes stay in the active page. */
    fun startSelectedMessageLoad(reference: MessageReference) {
        retireSelectedPreparation()
        val preparation = SelectedReaderPreparation()
        selectedPreparation = reference to preparation
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val read = InitialRead(generation) {
            val message = MessagingController.getInstance().loadMessage(reference.accountId, reference.folderId, reference.uid)
            if (preparation.isCurrent) {
                try {
                    loaderFactory.openSelectedReaderHtml(message, generation)?.let(preparation::offer)
                } catch (_: Exception) {
                    // Optional source acquisition must preserve the successful local read.
                }
            }
            message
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
                loaderFactory.prepareSelectedReaderHtml(reference, generation, preparation)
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

    internal fun nextInFolder(reference: MessageReference): MessageReference? {
        if (!isActive || messageReference != reference) return null
        return adapter.getMessageReference(viewPager.currentItem + 1)?.takeIf {
            it.accountId == reference.accountId && it.folderId == reference.folderId
        }
    }

    override fun onDestroy() {
        retireSelectedPreparation()
        initialRead?.second?.cancel(false)
        initialRead = null
        super.onDestroy()
    }

    private var activeMessageReference: MessageReference? = null
    private var restoredPage: MessageReaderPage? = null
    private val fragmentIds = MessageReaderFragmentIds()
    private var replacingPages = false
    private var viewStateRestored = false
    private var listViewModel: MessageListViewModel? = null
    private val messageListObserver = Observer<MessageListInfo> { updateMessageList(it.messageListItems) }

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
        override fun onPageScrollStateChanged(state: Int) {
            if (!replacingPages && state == ViewPager2.SCROLL_STATE_IDLE) {
                setActiveMessage(viewPager.currentItem)
            }
        }

        override fun onPageSelected(position: Int) {
            if (!replacingPages && position == viewPager.currentItem &&
                viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE
            ) {
                setActiveMessage(position)
            }
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // The child FragmentManager can already hold reader fragments restored after process death.
        childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().forEach { child ->
            val itemId = child.tag?.removePrefix("f")?.toLongOrNull() ?: return@forEach
            fragmentIds.remember(MessageReaderPage(child.messageReference, itemId))
        }
        viewStateRestored = true
        observeMessageList()
    }

    override fun onStop() {
        retireSelectedPreparation()
        super.onStop()
    }

    override fun onDestroyView() {
        retireSelectedPreparation()
        viewStateRestored = false
        restoredPage = adapter.getPage(messageReference)
        viewPager.unregisterOnPageChangeCallback(pageChangeCallback)
        viewPager.adapter = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MESSAGE_REFERENCE, messageReference.toIdentityString())
        val page = if (::adapter.isInitialized) adapter.getPage(messageReference) else restoredPage
        page?.let { outState.putLong(STATE_PAGE_ID, it.itemId) }
    }

    fun setViewModel(viewModel: MessageListViewModel) {
        if (listViewModel === viewModel) return
        listViewModel?.getMessageListLiveData()?.removeObserver(messageListObserver)
        listViewModel = viewModel
        if (viewStateRestored) observeMessageList()
    }

    private fun observeMessageList() {
        val liveData = listViewModel?.getMessageListLiveData() ?: return
        updateMessageList(liveData.value?.messageListItems.orEmpty())
        liveData.observe(viewLifecycleOwner, messageListObserver)
    }

    private fun updateMessageList(messageListItems: List<MessageListItem>) {
        if (viewPager.adapter != null && adapter.hasSameMailboxPages(messageListItems)) return
        val reference = messageReference
        val previousIndex = adapter.pages.indexOfFirst { it.reference == reference }
        val previousPage = adapter.pages.getOrNull(previousIndex) ?: restoredPage
        restoredPage = null
        val selectedPages = readerPagesFor(
            reference = reference,
            previousPage = previousPage,
            mailboxPages = messageListItems.map { MessageReaderPage(it.messageReference, it.uniqueId) },
            previousPosition = previousIndex.takeIf { it >= 0 && adapter.pages.size > 1 },
        )
        val pages = fragmentIds.resolve(selectedPages)
        if (viewPager.adapter != null && adapter.pages == pages) return
        val position = pages.indexOfFirst { it.reference == reference }

        // Ignore intermediate pager callbacks while it installs a new list or restores an old position.
        replacingPages = true
        try {
            adapter.pages = pages
            if (viewPager.adapter == null) viewPager.adapter = adapter
            if (position != viewPager.currentItem) viewPager.setCurrentItem(position, false)
        } finally {
            replacingPages = false
        }
        setActiveMessage(position)
    }

    private fun setActiveMessage(position: Int) {
        val newMessageReference = adapter.getMessageReference(position) ?: return
        if (newMessageReference == activeMessageReference) {
            // If the position of current message changes (e.g. because messages were added or removed from the list),
            // we ignore the event.
            return
        }

        if (selectedPreparation?.first != newMessageReference) retireSelectedPreparation()
        messageReference = newMessageReference
        activeMessageReference = newMessageReference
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

        var pages: List<MessageReaderPage> = emptyList()
            set(value) {
                if (field == value) return
                val diffResult = DiffUtil.calculateDiff(
                    MessagePageDiffCallback(oldPages = field, newPages = value),
                )

                field = value
                pageIds = value.mapTo(mutableSetOf()) { it.itemId }

                diffResult.dispatchUpdatesTo(this)
            }

        private var pageIds: Set<Long> = emptySet()

        override fun getItemCount(): Int {
            return pages.size
        }

        override fun getItemId(position: Int): Long {
            return pages[position].itemId
        }

        override fun containsItem(itemId: Long): Boolean {
            return itemId in pageIds
        }

        override fun createFragment(position: Int): Fragment {
            val page = pages[position]
            fragmentIds.remember(page)
            return MessageViewFragment.newInstance(page.reference, showAccountIndicator)
        }

        fun getMessageReference(position: Int): MessageReference? {
            return pages.getOrNull(position)?.reference
        }

        fun getPage(reference: MessageReference): MessageReaderPage? {
            return pages.firstOrNull { it.reference == reference }
        }

        fun hasSameMailboxPages(items: List<MessageListItem>): Boolean {
            return pages.size == items.size && pages.indices.all { index ->
                val page = pages[index]
                val item = items[index]
                page.reference.equals(item.account.id, item.folderId, item.messageUid) &&
                    (page.itemId == item.uniqueId || page.itemId == fragmentIds.idFor(page.reference))
            }
        }
    }

    private class MessagePageDiffCallback(
        private val oldPages: List<MessageReaderPage>,
        private val newPages: List<MessageReaderPage>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldPages.size

        override fun getNewListSize(): Int = newPages.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            return oldPages[oldItemPosition].itemId == newPages[newItemPosition].itemId
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            return oldPages[oldItemPosition] == newPages[newItemPosition]
        }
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
