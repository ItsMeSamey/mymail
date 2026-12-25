package app.smallthings.email.compat.feature.widget.unread

import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.legacy.mail.Message
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId

private const val TAG = "UnreadWidgetUpdateListener"

class UnreadWidgetUpdateListener(
    private val unreadWidgetUpdater: UnreadWidgetUpdater,
    private val logger: Logger,
) : SimpleMessagingListener() {

    @Suppress("TooGenericExceptionCaught")
    private fun updateUnreadWidget() {
        try {
            unreadWidgetUpdater.updateAll()
        } catch (e: Exception) {
            logger.error(TAG, e) { "Error while updating unread widget(s)" }
        }
    }

    override fun synchronizeMailboxRemovedMessage(
        accountId: AccountId,
        folderServerId: String,
        messageServerId: String,
    ) {
        updateUnreadWidget()
    }

    override fun synchronizeMailboxNewMessage(accountId: AccountId, folderServerId: String, message: Message) {
        updateUnreadWidget()
    }

    override fun folderStatusChanged(accountId: AccountId, folderId: Long) {
        updateUnreadWidget()
    }
}
