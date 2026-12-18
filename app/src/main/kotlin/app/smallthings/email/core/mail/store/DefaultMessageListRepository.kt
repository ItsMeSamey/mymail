package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import java.util.concurrent.CopyOnWriteArraySet
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.sql.MessageRowsQuery

class DefaultMessageListRepository(
    private val messageStoreManager: MessageStoreManager,
) : MessageListRepository {
    private val globalListeners = CopyOnWriteArraySet<MessageListChangedListener>()
    private val accountListeners = CopyOnWriteArraySet<Pair<AccountId, MessageListChangedListener>>()

    override fun addListener(listener: MessageListChangedListener) {
        globalListeners.add(listener)
    }

    override fun addListener(accountId: AccountId, listener: MessageListChangedListener) {
        accountListeners.add(accountId to listener)
    }

    override fun removeListener(listener: MessageListChangedListener) {
        globalListeners.remove(listener)

        val accountEntries = accountListeners.filter { it.second == listener }.toSet()
        if (accountEntries.isNotEmpty()) {
            accountListeners.removeAll(accountEntries)
        }
    }

    override fun notifyMessageListChanged(accountId: AccountId) {
        for (listener in globalListeners) {
            listener.onMessageListChanged()
        }

        for (listener in accountListeners) {
            if (listener.first == accountId) {
                listener.second.onMessageListChanged()
            }
        }
    }

    /** Apply this account's transient flags and deletions before mapping database rows. */
    override fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<T>): List<T> {
        val accountId = query.accountId
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val cache = MessageListCache.getCache(accountId)
        val mapper = if (cache.isEmpty()) messageMapper else CacheAwareMessageMapper(cache, messageMapper)
        return messageStore.getMessageRows(query, mapper)
    }
}
