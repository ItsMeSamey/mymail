package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.legacy.search.folderIdsFor
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.LegacyFolderIdFactory
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager

/**
 * Synchronizes the folders of a unified folder: each account's folder with the given role.
 *
 * Like refreshing a single folder, it also sends the account's pending messages.
 */
class UnifiedFolderSynchronizer(
    private val accountManager: LegacyAccountManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val folderSynchronizer: FolderSynchronizer,
) {
    fun synchronize(role: FolderRole, listener: MessagingListener?) {
        for ((accountId, folderId) in accountManager.folderIdsFor(role, outboxFolderManager)) {
            folderSynchronizer.synchronizeFolder(accountId, LegacyFolderIdFactory.of(folderId), listener)
            folderSynchronizer.sendPendingMessages(accountId, listener)
        }
    }
}
