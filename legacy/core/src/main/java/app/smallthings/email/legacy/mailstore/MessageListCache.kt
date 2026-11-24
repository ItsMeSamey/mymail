package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import kotlin.collections.set
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId

typealias MessageId = Long
typealias ThreadId = Long
typealias FolderId = Long
typealias FlagValue = Boolean

/**
 * Cache to bridge the time needed to write (user-initiated) changes to the database.
 */
class MessageListCache private constructor(private val accountId: AccountId) {
    private class PendingFlag(val value: Boolean)

    private val messageCache = mutableMapOf<MessageId, MutableMap<Flag, PendingFlag>>()
    private val threadCache = mutableMapOf<ThreadId, MutableMap<Flag, FlagValue>>()
    private val hiddenMessageCache = mutableMapOf<MessageId, FolderId>()

    private val pendingMoves = mutableMapOf<Pair<MessageId, FolderId>, Int>()

    fun getFlagForMessage(messageId: Long, flag: Flag): Boolean? {
        synchronized(messageCache) {
            val columnMap = messageCache[messageId]
            return columnMap?.get(flag)?.value
        }
    }

    fun getFlagForThread(threadRootId: Long, flag: Flag): Boolean? {
        synchronized(threadCache) {
            val columnMap = threadCache[threadRootId]
            return columnMap?.get(flag)
        }
    }

    /** Returns a completion callback that only releases this write's own optimistic values. */
    fun setFlagForMessages(messageIds: List<Long>, flag: Flag, value: Boolean): () -> Unit {
        val pending = PendingFlag(value)
        synchronized(messageCache) {
            for (messageId in messageIds) {
                val columnMap = messageCache.getOrPut(messageId) { mutableMapOf() }
                columnMap[flag] = pending
            }
        }

        notifyChange()
        return { removeFlagForMessages(messageIds, flag, pending) }
    }

    fun setValueForThreads(threadRootIds: List<Long>, flag: Flag, value: Boolean) {
        synchronized(threadCache) {
            for (threadRootId in threadRootIds) {
                val columnMap = threadCache.getOrPut(threadRootId) { mutableMapOf() }
                columnMap[flag] = value
            }
        }

        notifyChange()
    }

    private fun removeFlagForMessages(messageIds: List<Long>, flag: Flag, pending: PendingFlag) {
        synchronized(messageCache) {
            for (messageId in messageIds) {
                val columnMap = messageCache[messageId] ?: continue
                if (columnMap[flag] === pending) {
                    columnMap.remove(flag)
                    if (columnMap.isEmpty()) {
                        messageCache.remove(messageId)
                    }
                }
            }
        }
    }

    fun removeFlagForThreads(threadRootIds: List<Long>, flag: Flag) {
        synchronized(threadCache) {
            for (threadRootId in threadRootIds) {
                val columnMap = threadCache[threadRootId]
                if (columnMap != null) {
                    columnMap.remove(flag)
                    if (columnMap.isEmpty()) {
                        threadCache.remove(threadRootId)
                    }
                }
            }
        }
    }

    fun hideMessages(messages: List<LocalMessage>) {
        synchronized(hiddenMessageCache) {
            for (message in messages) {
                val messageId = message.databaseId
                val folderId = message.folder.databaseId
                hiddenMessageCache[messageId] = folderId
            }
        }

        notifyChange()
    }

    fun hideForMove(messages: List<LocalMessage>): () -> Unit {
        val keys = messages.map { it.databaseId to it.folder.databaseId }.toSet()
        synchronized(hiddenMessageCache) {
            for (key in keys) {
                pendingMoves[key] = pendingMoves.getOrDefault(key, 0) + 1
            }
        }
        notifyChange()
        var released = false
        return release@{
            synchronized(hiddenMessageCache) {
                if (released) return@release
                released = true
                for (key in keys) {
                    val count = pendingMoves.getValue(key)
                    if (count == 1) pendingMoves.remove(key) else pendingMoves[key] = count - 1
                }
            }
            notifyChange()
        }
    }

    fun isMessageHidden(messageId: Long, folderId: Long): Boolean {
        synchronized(hiddenMessageCache) {
            val hiddenInFolder = hiddenMessageCache[messageId]
            return hiddenInFolder == folderId || pendingMoves.containsKey(messageId to folderId)
        }
    }

    fun unhideMessages(messages: List<LocalMessage>) {
        synchronized(hiddenMessageCache) {
            for (message in messages) {
                val messageId = message.databaseId
                val folderId = message.folder.databaseId
                val hiddenInFolder = hiddenMessageCache[messageId]
                if (hiddenInFolder == folderId) {
                    hiddenMessageCache.remove(messageId)
                }
            }
        }
    }

    fun isEmpty(): Boolean {
        return isMessageCacheEmpty() && isThreadCacheEmpty() && isHiddenMessageCacheEmpty()
    }

    private fun isMessageCacheEmpty(): Boolean {
        return synchronized(messageCache) { messageCache.isEmpty() }
    }

    private fun isThreadCacheEmpty(): Boolean {
        return synchronized(threadCache) { threadCache.isEmpty() }
    }

    private fun isHiddenMessageCacheEmpty(): Boolean {
        return synchronized(hiddenMessageCache) { hiddenMessageCache.isEmpty() && pendingMoves.isEmpty() }
    }

    private fun notifyChange() {
        val messageListRepository = DI.get<MessageListRepository>()
        messageListRepository.notifyMessageListChanged(accountId)
    }

    companion object {
        private val instances = mutableMapOf<AccountId, MessageListCache>()

        @JvmStatic
        @Synchronized
        fun getCache(accountId: AccountId): MessageListCache {
            return instances.getOrPut(accountId) { MessageListCache(accountId) }
        }
    }
}
