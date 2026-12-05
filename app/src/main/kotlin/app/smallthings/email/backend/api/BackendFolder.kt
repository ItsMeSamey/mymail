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
    fun setLastChecked(timestamp: Long)
    fun setStatus(status: String?)
    fun isMessagePresent(messageServerId: String): Boolean
    fun getMessageFlags(messageServerId: String): Set<Flag>
    /** Download planning facts in request order. Missing rows have null entries. */
    fun getDownloadFlags(messageServerIds: List<String>): Array<LocalDownloadFlags?> =
        Array(messageServerIds.size) { index ->
            getMessageFlagsOrNull(messageServerIds[index])?.let { LocalDownloadFlags.from(it) }
        }

    fun getMessageFlagsOrNull(messageServerId: String): Set<Flag>? =
        if (isMessagePresent(messageServerId)) getMessageFlags(messageServerId) else null
    fun setMessageFlag(messageServerId: String, flag: Flag, value: Boolean)
    suspend fun saveMessage(message: Message, downloadState: MessageDownloadState)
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
