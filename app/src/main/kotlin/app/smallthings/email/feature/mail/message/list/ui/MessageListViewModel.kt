package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.search.legacy.LocalMessageSearchType
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import java.util.LinkedList
import net.thunderbird.components.core.logging.Logger

private const val TAG = "LegacyMessageListViewModel"

class MessageListViewModel(
    private val messageListLiveDataFactory: MessageListLiveDataFactory,
    private val logger: Logger,
) : ViewModel() {
    private var currentMessageListLiveData: MessageListLiveData? = null
    private val messageListLiveData = MediatorLiveData<MessageListInfo>()
    private val mutableLoadFailed = MutableLiveData(false)
    val loadFailed: LiveData<Boolean> = mutableLoadFailed

    internal val selectionState = MessageListSelectionState()

    val messageSortOverrides = LinkedList<Pair<MessageReference, MessageSortOverride>>()

    fun getMessageListLiveData(): LiveData<MessageListInfo> {
        return messageListLiveData
    }

    fun loadMessageList(config: MessageListConfig, forceUpdate: Boolean = false) {
        logger.debug(TAG) { "Loading message list, forceUpdate = $forceUpdate" }
        // A pure folder query already contains its selected UID. Keep its observer across
        // reader swipes, so repository notifications still publish actual mailbox changes.
        val active = config.activeMessage
        val root = config.search.conditions
        val condition = root.condition
        val query = if (active != null && config.search.type == LocalMessageSearchType.Account &&
            root.left == null && root.right == null && condition?.field == MessageSearchField.FOLDER && condition.attribute == SearchAttribute.EQUALS &&
            condition.value == active.folderId.toString()
        ) config.copy(activeMessage = null) else config
        if (!forceUpdate && currentMessageListLiveData?.config == query) return

        removeCurrentMessageListLiveData()

        val liveData = messageListLiveDataFactory.create(viewModelScope, query)
        currentMessageListLiveData = liveData

        messageListLiveData.addSource(liveData) { result ->
            when (result) {
                is MessageListInfo -> {
                    mutableLoadFailed.value = false
                    messageListLiveData.value = result
                }
                MessageListLoadResult.Failed -> {
                    // Both the list and the reader keep the last successfully loaded rows.
                    logger.error(TAG) { "Error loading message list" }
                    mutableLoadFailed.value = true
                }
            }
        }
    }

    fun retryMessageList() {
        currentMessageListLiveData?.config?.let { loadMessageList(it, forceUpdate = true) }
    }

    private fun removeCurrentMessageListLiveData() {
        currentMessageListLiveData?.let {
            currentMessageListLiveData = null
            messageListLiveData.removeSource(it)
        }
    }
}
