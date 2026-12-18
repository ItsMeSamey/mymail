package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendFolder.MoreMessages
import app.smallthings.email.legacy.mail.MessageDownloadState
import java.util.Date
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.compat.legacy.mailstore.MoreMessages as StoreMoreMessages
import app.smallthings.email.legacy.mail.Message as LegacyMessage

class LegacyMailBackendFolder(
    private val messageStore: MessageStore,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    folderServerId: String,
) : BackendFolder {
    private val folderId: Long
    override val name: String
    override val visibleLimit: Int = FixedAccountSettings.ALL_MESSAGES

    init {
        data class Init(val folderId: Long, val name: String)

        val init = messageStore.getFolder(folderServerId) { folder ->
            Init(
                folderId = folder.id,
                name = folder.name,
            )
        } ?: error("Couldn't find folder $folderServerId")

        folderId = init.folderId
        name = init.name
    }

    override fun getMessageServerIds(): Set<String> {
        return messageStore.getMessageServerIds(folderId)
    }

    override fun getAllMessagesAndEffectiveDates(): Map<String, Long?> {
        return messageStore.getAllMessagesAndEffectiveDates(folderId)
    }

    override fun destroyMessages(messageServerIds: List<String>) {
        messageStore.destroyMessages(folderId, messageServerIds)
    }

    override fun clearAllMessages() {
        val messageServerIds = messageStore.getMessageServerIds(folderId)
        messageStore.destroyMessages(folderId, messageServerIds)
    }

    override fun getMoreMessages(): MoreMessages {
        return messageStore.getFolder(folderId) { folder ->
            // A previously limited folder needs one full check to retire its pagination state.
            if (folder.moreMessages == StoreMoreMessages.FALSE) MoreMessages.FALSE else MoreMessages.UNKNOWN
        } ?: MoreMessages.UNKNOWN
    }

    override fun setMoreMessages(moreMessages: MoreMessages) {
        messageStore.setMoreMessages(folderId, moreMessages.toStoreMoreMessages())
    }

    override fun recordSync(timestamp: Long, status: String?) {
        messageStore.recordSync(folderId, timestamp, status)
    }

    override fun isMessagePresent(messageServerId: String): Boolean {
        return messageStore.isMessagePresent(folderId, messageServerId)
    }

    override fun getMessageFlags(messageServerId: String): Set<Flag> {
        return messageStore.getMessageFlags(folderId, messageServerId)
    }

    override fun getDownloadFlags(messageServerIds: List<String>): Array<LocalDownloadFlags?> =
        messageStore.getDownloadFlags(folderId, messageServerIds)

    override fun getMessageFlagsOrNull(messageServerId: String): Set<Flag>? =
        messageStore.getMessageFlagsOrNull(folderId, messageServerId)

    override fun applyPollFlags(page: app.smallthings.email.legacy.backend.api.PollFlags) {
        messageStore.applyPollFlags(folderId, page)
    }

    override suspend fun saveMessage(message: LegacyMessage, downloadState: MessageDownloadState) {
        requireMessageServerId(message)

        val messageData = saveMessageDataCreator.createSaveMessageData(message, downloadState)
        messageStore.saveRemoteMessage(folderId, message.uid, messageData)
    }

    override suspend fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, messages: List<LegacyMessage>) {
        if (page.folderId != folderId) {
            throw app.smallthings.email.core.common.exception.MessagingException("Mailbox identity changed")
        }
        messageStore.insertSearchResults(page, messages.map {
            saveMessageDataCreator.createSaveMessageData(it, MessageDownloadState.ENVELOPE)
        })
    }

    override fun getOldestMessageDate(): Date? {
        return messageStore.getOldestMessageDate(folderId)
    }

    override fun getFolderExtraString(name: String): String? {
        return messageStore.getFolderExtraString(folderId, name)
    }

    override fun setFolderExtraString(name: String, value: String?) {
        messageStore.setFolderExtraString(folderId, name, value)
    }

    override fun getFolderExtraNumber(name: String): Long? {
        return messageStore.getFolderExtraNumber(folderId, name)
    }

    override fun setFolderExtraNumber(name: String, value: Long) {
        messageStore.setFolderExtraNumber(folderId, name, value)
    }

    private fun MoreMessages.toStoreMoreMessages(): StoreMoreMessages = when (this) {
        MoreMessages.UNKNOWN -> StoreMoreMessages.UNKNOWN
        MoreMessages.FALSE -> StoreMoreMessages.FALSE
        MoreMessages.TRUE -> StoreMoreMessages.TRUE
    }

    private fun requireMessageServerId(message: LegacyMessage) {
        if (message.uid.isNullOrEmpty()) {
            error("Message requires a server ID to be set")
        }
    }
}
