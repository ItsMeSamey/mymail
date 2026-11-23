package app.smallthings.email.legacy.controller

import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.search.isNewMessages
import app.smallthings.email.legacy.search.isSingleFolder
import app.smallthings.email.legacy.search.folderIdsFor
import app.smallthings.email.legacy.search.unifiedFolderRole
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

internal class NotificationOperations(
    private val notificationController: NotificationController,
    private val accountManager: LegacyAccountManager,
    private val outboxFolderManager: OutboxFolderManager,
) {
    fun clearNotifications(search: LocalMessageSearch) {
        val unifiedFolderRole = search.unifiedFolderRole
        if (unifiedFolderRole != null) {
            clearUnifiedFolderNotifications(unifiedFolderRole)
        } else if (search.isNewMessages) {
            clearAllNotifications()
        } else if (search.isSingleFolder) {
            val account = search.firstAccount() ?: return
            val folderId = search.folderIds.first()
            clearNotifications(account.id, folderId)
        } else {
            // TODO: Remove notifications when updating the message list. That way we can easily remove only
            //  notifications for messages that are currently displayed in the list.
        }
    }

    private fun clearUnifiedFolderNotifications(role: FolderRole) {
        for ((accountId, folderId) in accountManager.folderIdsFor(role, outboxFolderManager)) {
            clearNotifications(accountId, folderId)
        }
    }

    private fun clearAllNotifications() {
        val accountIds = accountManager.findAll().map { it.id }
        for (accountId in accountIds) {
            notificationController.clearNewMailNotifications(accountId, clearNewMessageState = false)
        }
    }

    private fun clearNotifications(accountId: AccountId, folderId: Long) {
        notificationController.clearNewMailNotifications(accountId) { messageReferences ->
            messageReferences.filter { messageReference -> messageReference.folderId == folderId }
        }
    }

    private fun LocalMessageSearch.firstAccount(): LegacyAccount? {
        return accountManager.findById(accountIds.first())
    }
}
