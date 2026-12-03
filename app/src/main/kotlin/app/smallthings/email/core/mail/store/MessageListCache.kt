package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.controller.UiDeleteRow
import kotlin.collections.set
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId

typealias MessageId = Long
typealias ThreadId = Long
typealias FolderId = Long

/**
 * Cache to bridge the time needed to write (user-initiated) changes to the database.
 */
class MessageListCache private constructor(private val accountId: AccountId) {
    private class PendingFlag(val value: Boolean)

    private val messageCache = mutableMapOf<MessageId, MutableMap<Flag, PendingFlag>>()
    private val threadCache = mutableMapOf<ThreadId, MutableMap<Flag, PendingFlag>>()
    private val hiddenMessageCache = mutableMapOf<MessageId, FolderId>()

    private val pendingMoves = mutableMapOf<Pair<MessageId, FolderId>, Int>()

    private val stagedDeletions = mutableMapOf<UiDeleteRow, Int>()

    fun getFlagForMessage(messageId: Long, flag: Flag): Boolean? {
        synchronized(messageCache) {
            val columnMap = messageCache[messageId]
            return columnMap?.get(flag)?.value
        }
    }

    fun getFlagForThread(threadRootId: Long, flag: Flag): Boolean? {
        synchronized(threadCache) {
            val columnMap = threadCache[threadRootId]
            return columnMap?.get(flag)?.value
        }
    }

    fun setFlagForMessages(messageIds: List<Long>, flag: Flag, value: Boolean): () -> Unit =
        setPendingFlag(messageCache, messageIds, flag, value)

    fun setFlagForThreads(threadRootIds: List<Long>, flag: Flag, value: Boolean): () -> Unit =
        setPendingFlag(threadCache, threadRootIds, flag, value)

    private fun setPendingFlag(
        cache: MutableMap<Long, MutableMap<Flag, PendingFlag>>,
        ids: List<Long>,
        flag: Flag,
        value: Boolean,
    ): () -> Unit {
        val pending = PendingFlag(value)
        synchronized(cache) {
            for (id in ids) {
                cache.getOrPut(id) { mutableMapOf() }[flag] = pending
            }
        }

        notifyChange()
        return {
            synchronized(cache) {
                for (id in ids) {
                    val flags = cache[id] ?: continue
                    if (flags[flag] === pending) {
                        flags.remove(flag)
                        if (flags.isEmpty()) cache.remove(id)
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
        return hideRows(pendingMoves, messages.mapTo(mutableSetOf()) { it.databaseId to it.folder.databaseId })
    }

    internal fun stageDeletion(rows: Set<UiDeleteRow>): () -> Unit = hideRows(stagedDeletions, rows)

    private fun <K> hideRows(counts: MutableMap<K, Int>, keys: Set<K>): () -> Unit {
        synchronized(hiddenMessageCache) {
            for (key in keys) {
                counts[key] = counts.getOrDefault(key, 0) + 1
            }
        }
        var released = false
        val release = release@{
            synchronized(hiddenMessageCache) {
                if (released) return@release
                released = true
                for (key in keys) {
                    val count = counts.getValue(key)
                    if (count == 1) counts.remove(key) else counts[key] = count - 1
                }
            }
            notifyChange()
        }
        try {
            notifyChange()
        } catch (failure: Throwable) {
            // A caller cannot release a lease that failed before it was returned.
            try {
                release()
            } catch (rollback: Throwable) {
                if (rollback !== failure) failure.addSuppressed(rollback)
            }
            throw failure
        }
        return release
    }

    fun isMessageHidden(messageId: Long, folderId: Long): Boolean {
        synchronized(hiddenMessageCache) {
            val hiddenInFolder = hiddenMessageCache[messageId]
            return hiddenInFolder == folderId || pendingMoves.containsKey(messageId to folderId)
        }
    }

    internal fun isHiddenInList(id: Long, folderId: Long, uid: String, uidValidity: Long): Boolean =
        synchronized(hiddenMessageCache) {
            isMessageHidden(id, folderId) || stagedDeletions.isNotEmpty() &&
                UiDeleteRow(MessageReference(accountId, folderId, uid), id, uidValidity) in stagedDeletions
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
        return synchronized(hiddenMessageCache) { hiddenMessageCache.isEmpty() && pendingMoves.isEmpty() && stagedDeletions.isEmpty() }
    }

    internal fun notifyChange() {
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
