package app.smallthings.email.legacy.backend.api

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import java.util.Date
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags

// FIXME: add documentation
interface BackendFolder {
    val name: String
    val visibleLimit: Int

    fun getMessageServerIds(): Set<String>
    fun getAllMessagesAndEffectiveDates(): Map<String, Long?>
    fun destroyMessages(messageServerIds: List<String>)
    fun clearAllMessages()
    fun getMoreMessages(): MoreMessages
    fun setMoreMessages(moreMessages: MoreMessages)
    fun recordSync(timestamp: Long, status: String?)
    fun isMessagePresent(messageServerId: String): Boolean
    fun getMessageFlags(messageServerId: String): Set<Flag>
    /** Download planning facts in request order. Missing rows have null entries. */
    fun getDownloadFlags(messageServerIds: List<String>): Array<LocalDownloadFlags?> =
        Array(messageServerIds.size) { index ->
            getMessageFlagsOrNull(messageServerIds[index])?.let { LocalDownloadFlags.from(it) }
        }

    fun getMessageFlagsOrNull(messageServerId: String): Set<Flag>? =
        if (isMessagePresent(messageServerId)) getMessageFlags(messageServerId) else null
    fun applyPollFlags(page: PollFlags)
    suspend fun saveMessage(message: Message, downloadState: MessageDownloadState)
    suspend fun insertSearchResults(page: SearchPage, messages: List<Message>) {
        throw app.smallthings.email.core.common.exception.MessagingException("Search publication unsupported")
    }
    fun getOldestMessageDate(): Date?
    fun getFolderExtraString(name: String): String?
    fun setFolderExtraString(name: String, value: String?)
    fun getFolderExtraNumber(name: String): Long?
    fun setFolderExtraNumber(name: String, value: Long)

    enum class MoreMessages {
        UNKNOWN,
        FALSE,
        TRUE,
    }
}

/** A distinct-UID window. The store resolves deltas against live rows in its write transaction. */
class PollFlags internal constructor(
    val folder: String,
    val generation: Long,
    val ids: Array<String>,
    private val remote: ByteArray,
    private val mask: Int,
    private val delete: Boolean,
) {
    init { require(ids.size in 1..LIMIT && remote.size == ids.size) }

    internal val changed = BooleanArray(ids.size)

    // Never expose provisional changes on a failed statement or failed commit.
    internal inline fun publish(transaction: (LongArray) -> Boolean): Boolean {
        changed.fill(false)
        val rows = LongArray(ids.size)
        if (!transaction(rows)) return false
        for (i in rows.indices) changed[i] = rows[i] >= 0
        return true
    }

    internal fun observe(rows: LongArray, i: Int, snapshot: Long) {
        if (i !in rows.indices || rows[i] != 0L || snapshot == 0L ||
            (snapshot and 31L) != 0L || remote[i].toInt() !in 0..31
        ) {
            throw app.smallthings.email.core.common.exception.MessagingException("Invalid flag snapshot")
        }
        rows[i] = snapshot or remote[i].toLong()
    }

    internal fun plan(rows: LongArray) = FolderDownloadPlan.planFlags(rows, generation, mask, delete)

    internal companion object {
        const val LIMIT = 128
        val columns = arrayOf(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED, Flag.DELETED)
        inline fun bits(has: (Flag) -> Boolean): Int {
            var value = 0
            for (i in columns.indices) if (has(columns[i])) value = value or (1 shl i)
            return value
        }
    }
}
