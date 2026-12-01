package app.smallthings.email.legacy.controller

import app.smallthings.email.feature.account.AccountId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    fun synchronize(
        role: FolderRole,
        listener: MessagingListener?,
        visibleTargets: Map<AccountId, Long>? = null,
        onFinished: (Boolean) -> Unit = {},
    ) {
        val targets = accountManager.folderIdsFor(role, outboxFolderManager)
            .filter { (account, folder) -> visibleTargets == null || visibleTargets[account] == folder }
        if (targets.isEmpty()) {
            onFinished(true)
            return
        }
        val remaining = AtomicInteger(targets.size)
        val allSucceeded = AtomicBoolean(true)
        for ((accountId, folderId) in targets) {
            folderSynchronizer.synchronizeFolder(accountId, LegacyFolderIdFactory.of(folderId), listener) { success ->
                if (!success) allSucceeded.set(false)
                if (remaining.decrementAndGet() == 0) onFinished(allSucceeded.get())
            }
            folderSynchronizer.sendPendingMessages(accountId, listener)
        }
    }
}
