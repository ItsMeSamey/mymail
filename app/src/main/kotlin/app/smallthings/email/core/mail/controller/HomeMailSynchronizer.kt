package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.search.folderIdFor
import app.smallthings.email.backend.LaunchBackend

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
        val selected = linkedSetOf<AccountId>()
        for (account in accountManager.findAll()) {
            val id = account.id
            val requested = id in accountIds
            val matches = requested && role != null &&
                remoteFolders[id]?.let { it == account.folderIdFor(role, outboxFolderManager) } == true
            if (LaunchBackend.SyncRule.Home.plan(requested, role != null, matches) != 0) selected.add(id)
        }
        if (selected.isEmpty()) return onFinished(true)

        val progress = IntArray(selected.size + 2).also { it[0] = selected.size }
        selected.forEachIndexed { slot, id ->
            controller.sendPendingMessages(id, listener)
            controller.synchronizeAccountForManualRefresh(id, remoteFolders[id], listener) { success ->
                val result = synchronized(progress) { LaunchBackend.syncCompleteV1(progress, slot, success) }
                check(result in 0..2)
                if (result != 0) onFinished(result == 1)
            }
        }
    }
}
