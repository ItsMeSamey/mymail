package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId

typealias MessageId = Long
typealias ThreadId = Long
typealias FolderId = Long

internal fun Int.overrideAt(lane: Int): Boolean? = when ((this ushr (lane * 2)) and 3) {
    1 -> false
    2 -> true
    else -> null
}

/**
 * Cache to bridge the time needed to write (user-initiated) changes to the database.
 */
class MessageListCache private constructor(private val accountId: AccountId) {
    // Nonzero only while this account has pending rows. The ordinary cached
    // list path uses one volatile read and does not enter JNI at all.
    @Volatile private var handle = 0L
    private var sequence = 0L

    private external fun changeV1(
        handle: Long, ticket: Long, operation: Int, rows: LongArray?, labels: Array<String>?,
    ): Long

    private external fun queryV1(
        handle: Long, mode: Int, id: Long, thread: Long, folder: Long, generation: Long, uid: String?,
    ): Int

    private fun Flag.field(): Int = when (this) {
        Flag.SEEN -> 0
        Flag.FLAGGED -> 1
        Flag.ANSWERED -> 2
        Flag.FORWARDED -> 3
        else -> ordinal + 4
    }

    private fun lookup(mode: Int, id: Long): Boolean? {
        val scope = handle
        return if (scope == 0L) null else queryV1(scope, mode, id, 0, 0, 0, null).overrideAt(0)
    }

    fun getFlagForMessage(messageId: Long, flag: Flag): Boolean? = lookup(flag.field() * 2, messageId)
    fun getFlagForThread(threadRootId: Long, flag: Flag): Boolean? = lookup(flag.field() * 2 + 1, threadRootId)

    fun setFlagForMessages(messageIds: List<Long>, flag: Flag, value: Boolean): () -> Unit =
        lease(flag.field() * 4 + (if (value) 1 else 0), messageIds.toLongArray())

    fun setFlagForThreads(threadRootIds: List<Long>, flag: Flag, value: Boolean): () -> Unit =
        lease(flag.field() * 4 + (if (value) 3 else 2), threadRootIds.toLongArray())

    private fun keys(messages: List<LocalMessage>): LongArray {
        val words = LongArray(Math.multiplyExact(messages.size, 2))
        messages.forEachIndexed { i, message ->
            words[2 * i] = message.databaseId
            words[2 * i + 1] = message.folder.databaseId
        }
        return words
    }

    fun hideMessages(messages: List<LocalMessage>) {
        change(-1, keys(messages))
        notifyChange()
    }

    fun unhideMessages(messages: List<LocalMessage>) { change(-2, keys(messages)) }
    fun hideForMove(messages: List<LocalMessage>): () -> Unit = lease(-3, keys(messages))

    internal fun stageDeletion(rows: Set<UiDeleteRow>): () -> Unit {
        val keys = LongArray(Math.multiplyExact(rows.size, 3))
        val iterator = rows.iterator()
        val uids = Array(rows.size) { i ->
            val row = iterator.next()
            check(row.reference.accountId == accountId)
            keys[3 * i] = row.databaseId
            keys[3 * i + 1] = row.reference.folderId
            keys[3 * i + 2] = row.uidValidity
            row.reference.uid
        }
        return lease(-4, keys, uids)
    }

    @Synchronized
    private fun change(operation: Int, rows: LongArray, labels: Array<String>? = null): Long {
        MailNativeLibrary.load()
        sequence = Math.incrementExact(sequence)
        handle = changeV1(handle, sequence, operation, rows, labels)
        return sequence
    }

    private fun lease(operation: Int, rows: LongArray, labels: Array<String>? = null): () -> Unit {
        val ticket = change(operation, rows, labels)
        var released = false
        val release = release@{
            synchronized(this) {
                if (released) return@release
                if (handle != 0L) handle = changeV1(handle, ticket, -5, null, null)
                released = true
            }
            if (operation < 0) notifyChange()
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
        val scope = handle
        return scope != 0L && queryV1(scope, -1, messageId, 0, folderId, 0, null) < 0
    }

    internal fun isHiddenInList(id: Long, folderId: Long, uid: String, uidValidity: Long): Boolean =
        project(id, 0, folderId, uid, uidValidity) < 0

    internal fun project(id: Long, thread: Long, folder: Long, uid: String, generation: Long): Int {
        val scope = handle
        return if (scope == 0L) 0 else queryV1(scope, -2, id, thread, folder, generation, uid)
    }

    fun isEmpty(): Boolean = handle == 0L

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
