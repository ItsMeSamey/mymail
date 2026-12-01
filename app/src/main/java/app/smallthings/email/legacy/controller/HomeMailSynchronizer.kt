package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.search.folderIdFor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Runs the Home pull once per participating configured account, including its displayed remote folder. */
class HomeMailSynchronizer(
    private val accountManager: LegacyAccountManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val controller: MessagingController,
) {
    fun synchronize(
        accountIds: Set<AccountId>,
        role: FolderRole?,
        remoteFolders: Map<AccountId, Long>,
        listener: MessagingListener?,
        onFinished: (Boolean) -> Unit,
    ) {
        val accounts = accountManager.findAll().filter { account ->
            account.id in accountIds && (role == null ||
                remoteFolders[account.id]?.let { it == account.folderIdFor(role, outboxFolderManager) } == true)
        }.distinctBy { it.id }
        if (accounts.isEmpty()) {
            onFinished(true)
            return
        }

        val remaining = AtomicInteger(accounts.size)
        val allSucceeded = AtomicBoolean(true)
        for (account in accounts) {
            controller.sendPendingMessages(account.id, listener)
            controller.synchronizeAccountForManualRefresh(account.id, remoteFolders[account.id], listener) { success ->
                if (!success) allSucceeded.set(false)
                if (remaining.decrementAndGet() == 0) onFinished(allSucceeded.get())
            }
        }
    }
}
