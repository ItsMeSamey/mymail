package app.smallthings.email.legacy.ui.messagelist

import kotlinx.coroutines.Deferred
import androidx.appcompat.view.ActionMode
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

/** Message-list operations used by the host activity and its message handler. */
@Suppress("TooManyFunctions")
interface MessageListFragmentBridgeContract {
    val legacyViewModel: MessageListViewModel
    var isActive: Boolean
    val fragmentActivity: FragmentActivity?

    // used on both MessageListFragment and MessageListHandler
    fun updateFooterText(text: String?)

    // used on both MessageListFragment and MessageHomeActivity
    fun updateTitle()

    // region [used on MessageListHandler]
    fun progress(progress: Boolean)
    fun folderLoading(folderId: Long, loading: Boolean)
    fun remoteSearchFinished()
    // endregion [used on MessageListHandler]

    // region [ used on MessageHomeActivity ]
    val localSearch: LocalMessageSearch
    val isShowAccountIndicator: Boolean
    fun isSearchViewCollapsed(): Boolean
    fun expandSearchView()
    fun onCompose()
    fun onCycleSort()
    fun collapseSearchView()
    fun onReverseSort()
    fun onDelete()
    fun toggleMessageSelect()
    fun onToggleFlagged()
    fun onToggleRead()
    fun onMove()
    fun onArchive()
    fun onCopy()
    fun finishActionMode()
    fun setActiveMessage(messageReference: MessageReference?)
    fun ownsPressedDocument(reference: MessageReference): Boolean = false
    fun takePressedDocument(reference: MessageReference): Deferred<Long?>? = null
    fun transferPressedRenderer(reference: MessageReference, target: MessageViewContainerFragment) = Unit
    fun retirePressedRenderer() = Unit
    fun onFullyActive()
    // endregion [ methods used on MessageHomeActivity ]

    interface MessageListFragmentListener {
        fun setMessageListProgressEnabled(enable: Boolean)
        fun setMessageListProgress(level: Int)
        fun showThread(accountId: AccountId, threadRootId: Long)
        fun openMessage(messageReference: MessageReference)
        fun openMessageAsPlainText(messageReference: MessageReference)
        fun canStageRowDocument(): Boolean = false
        fun readerOwnsDocument(reference: MessageReference, item: MessageListItem, list: RecyclerView?): Boolean = false
        fun setMessageListTitle(title: String, subtitle: String? = null)
        fun onCompose(accountId: AccountId?)
        fun startSearch(query: String, accountId: AccountId?, folderId: Long?): Boolean
        fun startSupportActionMode(callback: ActionMode.Callback): ActionMode?
        fun goBack()

        companion object Companion {
            const val MAX_PROGRESS = 10000
        }
    }

    /** Creates the message list with the requested search and threading behavior. */
    interface Factory {
        /**
         * @param search The search query that defines which messages to display.
         * @param isThreadDisplay Whether this list displays a single thread.
         * @param threadedList Initial conversation grouping preference.
         * @param allowThreading Whether this route can group conversations when the setting changes.
         */
        fun newInstance(
            search: LocalMessageSearch,
            isThreadDisplay: Boolean,
            threadedList: Boolean,
            allowThreading: Boolean = !isThreadDisplay,
        ): MessageListFragmentBridgeContract
    }

    companion object {
        const val ARG_SEARCH = "searchObject"
        const val ARG_THREADED_LIST = "showingThreadedList"
        const val ARG_IS_THREAD_DISPLAY = "isThreadedDisplay"

        const val STATE_SELECTED_MESSAGES = "selectedMessages"
        const val STATE_ACTIVE_MESSAGES = "activeMessages"
        const val STATE_ACTIVE_MESSAGE = "activeMessage"
        const val STATE_REMOTE_SEARCH_PERFORMED = "remoteSearchPerformed"
        const val STATE_SEARCH_VIEW_QUERY = "searchViewQuery"
        const val STATE_SEARCH_VIEW_ICONIFIED = "searchViewIconified"
        const val STATE_MESSAGE_LIST_APPEARANCE = "messageListAppearance"
    }
}
