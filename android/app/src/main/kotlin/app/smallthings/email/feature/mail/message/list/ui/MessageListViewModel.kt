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
import net.thunderbird.components.core.logging.Logger

private const val TAG = "LegacyMessageListViewModel"

class MessageListViewModel(
    private val messageListLiveDataFactory: MessageListLiveDataFactory,
    private val logger: Logger,
) : ViewModel() {
    private var currentMessageListLiveData: MessageListLiveData? = null
    private val publication = InboxPublication()
    private val messageListLiveData = MediatorLiveData<MessageListInfo>()
    private val mutableLoadFailed = MutableLiveData(false)
    val loadFailed: LiveData<Boolean> = mutableLoadFailed

    internal val selectionState = MessageListSelectionState()

    internal var messageSortOverrides: Map<MessageReference, MessageSortOverride> = emptyMap()

    fun getMessageListLiveData(): LiveData<MessageListInfo> {
        return messageListLiveData
    }

    // The reader and list may keep last-good rows, but an older query cannot authorize new work.
    internal fun rowsRevision(result: MessageListInfo): Long =
        if (messageListLiveData.value === result) publication.revision else 0L

    internal fun ownsRowsRevision(revision: Long): Boolean = revision != 0L && publication.revision == revision

    fun loadMessageList(config: MessageListConfig, forceUpdate: Boolean = false) {
        logRequest(forceUpdate)
        val query = scopedQuery(config)
        val previous = currentMessageListLiveData
        val ticket = publication.issue(forceUpdate, !forceUpdate && previous?.config == query)
        if (ticket != 0L) bindQuery(previous, query, ticket)
    }

    private fun logRequest(forceUpdate: Boolean) {
        logger.debug(TAG) { "Loading message list, forceUpdate = $forceUpdate" }
    }

    private fun scopedQuery(config: MessageListConfig): MessageListConfig {
        // A pure folder query already contains its selected UID. Keep its observer across
        // reader swipes, so repository notifications still publish actual mailbox changes.
        val active = config.activeMessage
        val root = config.search.conditions
        val condition = root.condition
        return if (active != null && config.search.type == LocalMessageSearchType.Account &&
            root.left == null && root.right == null && condition?.field == MessageSearchField.FOLDER && condition.attribute == SearchAttribute.EQUALS &&
            condition.value == active.folderId.toString()
        ) config.copy(activeMessage = null) else config
    }

    private fun bindQuery(previous: MessageListLiveData?, query: MessageListConfig, ticket: Long) {
        currentMessageListLiveData = null
        previous?.let { messageListLiveData.removeSource(it) }
        if (!publication.owns(ticket)) return
        val liveData = messageListLiveDataFactory.create(viewModelScope, query)
        if (!publication.owns(ticket)) return
        currentMessageListLiveData = liveData
        messageListLiveData.addSource(liveData) { result ->
            if (!publication.owns(ticket)) return@addSource
            when (result) {
                is MessageListInfo -> {
                    if (!publication.prepare(ticket)) return@addSource
                    // Error observers may replace the source during this host effect.
                    mutableLoadFailed.value = false
                    if (publication.publish(ticket)) messageListLiveData.value = result
                }
                MessageListLoadResult.Failed -> {
                    logger.error(TAG) { "Error loading message list" }
                    if (publication.fail(ticket)) mutableLoadFailed.value = true
                }
            }
        }
    }

    fun retryMessageList(): Boolean {
        val previous = currentMessageListLiveData ?: return false
        val config = previous.config
        val failed = publication.retryCandidate()
        if (failed == 0L) return false

        // Logging can synchronously install a new query. A retry owns only
        // the same source while it is failed, never a replacement or a recovered source.
        logRequest(forceUpdate = true)
        val query = scopedQuery(config)
        if (currentMessageListLiveData !== previous) return false
        val ticket = publication.retry(failed)
        if (ticket == 0L) return false
        bindQuery(previous, query, ticket)
        return true
    }
}
