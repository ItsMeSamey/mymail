package app.smallthings.email.legacy.ui.messagelist

import androidx.appcompat.view.ActionMode
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId

interface MessageListFragmentListener {
    fun setMessageListProgressEnabled(fragment: LegacyMessageListFragment, enable: Boolean)
    fun ownsMessageList(fragment: LegacyMessageListFragment): Boolean = false
    fun setRemoteMessageListProgressEnabled(fragment: LegacyMessageListFragment, enable: Boolean) = Unit
    fun setMessageListProgress(fragment: LegacyMessageListFragment, level: Int)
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

    companion object {
        const val MAX_PROGRESS = 10000
    }
}
