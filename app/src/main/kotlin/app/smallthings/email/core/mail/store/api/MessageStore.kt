package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Header
import java.util.Date
import kotlin.jvm.Throws
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.compat.legacy.message.controller.MessageCounts

data class AccountCountScope(
    val inbox: Long?, val outbox: Long, val trash: Long?, val drafts: Long?, val spam: Long?, val sent: Long?,
)

enum class FolderSetting(val key: String) {
    VISIBLE("visible"),
    IN_TOP_GROUP("in_top_group"),
    SYNC("sync_enabled"),
    PUSH("push_enabled"),
    NOTIFICATIONS("notifications_enabled"),
}

data class FolderSettingSnapshot(val revision: String, val values: Map<FolderSetting, Boolean>)

data class FolderSettingWrite(val snapshot: FolderSettingSnapshot, val changed: Boolean)

/**
 * Functions for accessing and modifying locally stored messages.
 *
 * The goal is for this to gradually replace [LocalStore]. Once complete, apps will be able to provide their own
 * storage implementation.
 */
@Suppress("TooManyFunctions")
interface MessageStore {
    fun folderSettingSnapshot(folderId: Long): FolderSettingSnapshot? = null

    /** Validate and admit inside the storage transaction, publish listeners only after commit. */
    fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? = null

    /** Conditional body replacement; unsupported stores decline without writing. */
    fun replaceDownloadedMessage(
        folderId: Long, uid: String, messageId: Long, rootId: Long, generation: String, data: SaveMessageData, stillCurrent: () -> Boolean,
    ): Boolean = false

    /** Save a remote message in this store. */
    fun saveRemoteMessage(folderId: Long, messageServerId: String, messageData: SaveMessageData)

    /** Insert only still-missing search results; never downgrade a concurrent body download. */
    fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, rows: List<SaveMessageData>): Boolean =
        throw MessagingException("Search publication unsupported")

    /**
     * Save a local message in this store.
     *
     * @param existingMessageId The message with this ID is replaced if not `null`.
     * @return The message ID of the saved message.
     */
    fun saveLocalMessage(folderId: Long, messageData: SaveMessageData, existingMessageId: Long? = null): Long

    /**
     * Copy a message to another folder.
     *
     * @return The message's database ID in the destination folder.
     */
    fun copyMessage(messageId: Long, destinationFolderId: Long): Long

    /**
     * Copy messages to another folder.
     *
     * @return A mapping of the original message database ID to the new message database ID.
     */
    fun copyMessages(messageIds: Collection<Long>, destinationFolderId: Long): Map<Long, Long> {
        return messageIds
            .map { messageId ->
                messageId to copyMessage(messageId, destinationFolderId)
            }
            .toMap()
    }

    /**
     * Move a message to another folder.
     *
     * @return The message's database ID in the destination folder. This will most likely be different from the
     *   messageId passed to this function.
     */
    fun moveMessage(messageId: Long, destinationFolderId: Long): Long

    /**
     * Move messages to another folder.
     *
     * @return A mapping of the original message database ID to the new message database ID.
     */
    fun moveMessages(messageIds: Collection<Long>, destinationFolderId: Long): Map<Long, Long> {
        return messageIds
            .map { messageId ->
                messageId to moveMessage(messageId, destinationFolderId)
            }
            .toMap()
    }

    /**
     * Set message flags.
     */
    fun setFlag(messageIds: Collection<Long>, flag: Flag, set: Boolean)

    /**
     * Set or remove a flag on a message.
     */
    fun setMessageFlag(folderId: Long, messageServerId: String, flag: Flag, set: Boolean)

    fun applyPollFlags(folderId: Long, page: app.smallthings.email.legacy.backend.api.PollFlags): Boolean

    /**
     * Clear the new message state for all messages.
     */
    fun clearNewMessageState()

    /**
     * Retrieve the server ID for a given message.
     */
    fun getMessageServerId(messageId: Long): String?

    /**
     * Retrieve the server IDs for the given messages.
     *
     * @return A mapping of the message database ID to the message server ID.
     */
    fun getMessageServerIds(messageIds: Collection<Long>): Map<Long, String>

    /**
     * Retrieve server IDs for all remote messages in the given folder.
     */
    fun getMessageServerIds(folderId: Long): Set<String>

    /**
     * Check if a message is present in the store.
     */
    fun isMessagePresent(folderId: Long, messageServerId: String): Boolean

    /**
     * Get the flags associated with a message.
     */
    fun getMessageFlags(folderId: Long, messageServerId: String): Set<Flag>

    fun getDownloadFlags(folderId: Long, messageServerIds: List<String>): Array<LocalDownloadFlags?> =
        Array(messageServerIds.size) { index ->
            getMessageFlagsOrNull(folderId, messageServerIds[index])?.let { LocalDownloadFlags.from(it) }
        }

    fun getMessageFlagsOrNull(folderId: Long, messageServerId: String): Set<Flag>? =
        if (isMessagePresent(folderId, messageServerId)) getMessageFlags(folderId, messageServerId) else null

    /**
     * Retrieve server IDs and dates for all remote messages in the given folder.
     */
    fun getAllMessagesAndEffectiveDates(folderId: Long): Map<String, Long?>

    /** Read rows for a prepared query belonging to this account store. */
    fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<out T?>): List<T>

    /** Read flat rows for a trusted storage predicate and its bound arguments. */
    fun <T> getMessages(
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        messageMapper: MessageMapper<out T?>,
    ): List<T>

    /**
     * Retrieve the date of the oldest message in the given folder.
     */
    fun getOldestMessageDate(folderId: Long): Date?

    /**
     * Retrieve the header fields of a message.
     */
    fun getHeaders(folderId: Long, messageServerId: String): List<Header>

    /**
     * Read the first Date, From, Sender, Reply-To, To, Cc and Bcc fields, in that order.
     */
    fun getMessageDetailFields(folderId: Long, messageServerId: String): Array<String?>

    /**
     * Return the size of this message store in bytes.
     */
    fun getSize(): Long

    /**
     * Remove messages from the store.
     */
    fun destroyMessages(folderId: Long, messageServerIds: Collection<String>)

    /**
     * Create folders.
     */
    @Throws(MessagingException::class)
    fun createFolders(folders: List<CreateFolderInfo>): Set<Long>

    /**
     * Retrieve information about a folder.
     *
     * @param mapper A function to map the values read from the store to a domain-specific object.
     * @return The value returned by [mapper] or `null` if the folder wasn't found.
     */
    fun <T> getFolder(folderId: Long, mapper: FolderMapper<T>): T?

    /**
     * Retrieve information about a folder.
     *
     * @param mapper A function to map the values read from the store to a domain-specific object.
     * @return The value returned by [mapper] or `null` if the folder wasn't found.
     */
    fun <T> getFolder(folderServerId: String, mapper: FolderMapper<T>): T?

    /**
     * Retrieve folders.
     *
     * @param mapper A function to map the values read from the store to a domain-specific object.
     * @return A list of values returned by [mapper].
     */
    @Throws(MessagingException::class)
    fun <T> getFolders(excludeLocalOnly: Boolean, mapper: FolderMapper<T>): List<T>

    @Throws(MessagingException::class)
    fun getPushFolders(): List<RemoteFolder>

    /**
     * Retrieve folders with their unread count.
     *
     * For the Outbox the total number of messages will be returned.
     */
    fun <T> getDisplayFolders(includeHiddenFolders: Boolean, outboxFolderId: Long?, mapper: FolderMapper<T>): List<T>

    /**
     * Find a folder with the given server ID and return its store ID.
     */
    fun getFolderId(folderServerId: String): Long?

    /**
     * Find a folder with the given store ID and return its server ID.
     */
    fun getFolderServerId(folderId: Long): String?

    /**
     * Retrieve the number of messages in a folder.
     */
    fun getMessageCount(folderId: Long): Int

    /**
     * Retrieve the number of unread messages in a folder.
     */
    fun getUnreadMessageCount(folderId: Long): Int

    /** Both badges must describe the same SQLite snapshot. */
    fun getMessageCounts(
        conditions: SearchConditionTreeNode?, account: AccountCountScope? = null, unifiedFolderId: Long? = null,
    ): MessageCounts

    /**
     * Update a folder's name and type.
     *
     * @throws MessagingException in case it fails changing the folder in the local database.
     */
    @Throws(MessagingException::class)
    fun changeFolder(folderServerId: String, name: String, type: FolderType)

    /**
     * Update settings of a single folder.
     */
    fun updateFolderSettings(folderDetails: FolderDetails)

    /** Commit supplied toggles as one local change. An empty patch does not notify. */
    fun patchFolderSettings(patch: PartialUpdatableFolderDetails): Boolean

    /**
     * Update the push setting of a folder.
     */
    fun setPushEnabled(folderId: Long, enable: Boolean)

    /**
     * Get the 'more messages' state of a folder.
     */
    fun hasMoreMessages(folderId: Long): MoreMessages?

    /**
     * Update the 'more messages' state of a folder.
     */
    fun setMoreMessages(folderId: Long, moreMessages: MoreMessages)

    /**
     * Publish the poll timestamp and status together, so neither can describe an older pass.
     */
    fun recordSync(folderId: Long, timestamp: Long, status: String?)

    /**
     * Update folder status message.
     */
    fun setStatus(folderId: Long, status: String?)

    /**
     * Update a folder's "visible limit" value.
     */
    fun setVisibleLimit(folderId: Long, visibleLimit: Int)

    /**
     * Disable the push setting of all folders.
     */
    fun setPushDisabled()

    /**
     * Returns `true` if there is at least one folder with the push setting enabled.
     */
    fun hasPushEnabledFolder(): Boolean

    /**
     * Delete folders.
     */
    fun deleteFolders(folderServerIds: List<String>)

    /**
     * Retrieve a string property by name.
     *
     * For everything that doesn't fit into existing structures this message store offers a generic key/value store.
     */
    fun getExtraString(name: String): String?

    /**
     * Create or update a string property.
     */
    fun setExtraString(name: String, value: String)

    /**
     * Retrieve a number property by name.
     */
    fun getExtraNumber(name: String): Long?

    /**
     * Create or update a number property.
     */
    fun setExtraNumber(name: String, value: Long)

    /**
     * Retrieve a string property associated with the given folder.
     */
    fun getFolderExtraString(folderId: Long, name: String): String?

    /**
     * Create or update a string property associated with the given folder.
     */
    fun setFolderExtraString(folderId: Long, name: String, value: String?)

    /**
     * Retrieve a number property associated with the given folder.
     */
    fun getFolderExtraNumber(folderId: Long, name: String): Long?

    /**
     * Create or update a number property associated with the given folder.
     */
    fun setFolderExtraNumber(folderId: Long, name: String, value: Long)

    /**
     * Optimize the message store with the goal of using the minimal amount of disk space.
     */
    fun compact()
}
