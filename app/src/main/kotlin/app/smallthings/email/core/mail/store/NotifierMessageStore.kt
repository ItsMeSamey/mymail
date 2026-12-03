package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance

/**
 * [MessageStore] wrapper that triggers notifications on certain changes to the message store.
 */
class NotifierMessageStore(
    private val messageStore: MessageStore,
    private val localStore: LocalStore,
) : MessageStore by messageStore {

    override fun replaceDownloadedMessage(
        folderId: Long, uid: String, messageId: Long, rootId: Long, generation: String, data: SaveMessageData, stillCurrent: () -> Boolean,
    ): Boolean = messageStore.replaceDownloadedMessage(folderId, uid, messageId, rootId, generation, data, stillCurrent).also {
        if (it) {
            StorageQuotaMaintenance.interactiveDownloadCompleted()
            notifyChange()
        }
    }

    override fun saveRemoteMessage(folderId: Long, messageServerId: String, messageData: SaveMessageData) {
        messageStore.saveRemoteMessage(folderId, messageServerId, messageData)
        StorageQuotaMaintenance.downloaded()
        notifyChange()
    }

    override fun saveLocalMessage(folderId: Long, messageData: SaveMessageData, existingMessageId: Long?): Long {
        return messageStore.saveLocalMessage(folderId, messageData, existingMessageId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun copyMessage(messageId: Long, destinationFolderId: Long): Long {
        return messageStore.copyMessage(messageId, destinationFolderId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun moveMessage(messageId: Long, destinationFolderId: Long): Long {
        return messageStore.moveMessage(messageId, destinationFolderId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun setFlag(messageIds: Collection<Long>, flag: Flag, set: Boolean) {
        messageStore.setFlag(messageIds, flag, set)
        notifyChange()
    }

    override fun setMessageFlag(folderId: Long, messageServerId: String, flag: Flag, set: Boolean) {
        messageStore.setMessageFlag(folderId, messageServerId, flag, set)
        notifyChange()
    }

    override fun setNewMessageState(folderId: Long, messageServerId: String, newMessage: Boolean) {
        messageStore.setNewMessageState(folderId, messageServerId, newMessage)
        notifyChange()
    }

    override fun clearNewMessageState() {
        messageStore.clearNewMessageState()
        notifyChange()
    }

    override fun destroyMessages(folderId: Long, messageServerIds: Collection<String>) {
        messageStore.destroyMessages(folderId, messageServerIds)
        StorageQuotaMaintenance.contentChanged()
        notifyChange()
    }

    override fun setMoreMessages(folderId: Long, moreMessages: MoreMessages) {
        messageStore.setMoreMessages(folderId, moreMessages)
        notifyChange()
    }

    private fun notifyChange() {
        localStore.notifyChange()
    }
}
