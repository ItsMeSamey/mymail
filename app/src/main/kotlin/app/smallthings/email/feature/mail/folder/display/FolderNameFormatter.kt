package app.smallthings.email.compat.legacy.ui.folder

import android.content.res.Resources
import app.smallthings.email.android.R
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener
import app.smallthings.email.compat.legacy.mailstore.FolderTypeMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerRegistry
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.legacy.search.configuredFolderId
import java.text.Collator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

class FolderNameFormatter(private val resources: Resources) {
    fun displayName(folder: Folder): String {
        return if (folder.isLocalOnly) {
            localFolderDisplayName(folder)
        } else {
            remoteFolderDisplayName(folder)
        }
    }

    private fun localFolderDisplayName(folder: Folder) = when (folder.type) {
        FolderType.OUTBOX -> resources.getString(R.string.special_mailbox_name_outbox)
        FolderType.DRAFTS -> resources.getString(R.string.special_mailbox_name_drafts)
        FolderType.SENT -> resources.getString(R.string.special_mailbox_name_sent)
        FolderType.TRASH -> resources.getString(R.string.special_mailbox_name_trash)
        else -> folder.name
    }

    private fun remoteFolderDisplayName(folder: Folder) = when (folder.type) {
        FolderType.INBOX -> resources.getString(R.string.special_mailbox_name_inbox)
        else -> folder.name
    }

    fun displayName(folder: RemoteFolder) = when (folder.type) {
        FolderType.INBOX -> resources.getString(R.string.special_mailbox_name_inbox)
        else -> folder.name
    }
}

internal fun folderDrawable(code: Int): Int = when (code) {
    1 -> R.drawable.ic_inbox
    2 -> R.drawable.ic_outbox
    3 -> R.drawable.ic_send
    4 -> R.drawable.ic_delete
    5 -> R.drawable.ic_draft
    6 -> R.drawable.ic_archive
    7 -> R.drawable.ic_report
    else -> R.drawable.ic_folder
}

internal fun FolderType.drawableResource(): Int = folderDrawable(homeIconCode)

class DefaultDisplayFolderRepository(
    private val accountManager: LegacyAccountManager,
    private val messagingController: MessagingControllerRegistry,
    private val messageStoreManager: MessageStoreManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DisplayFolderRepository {
    private val sortForDisplay =
        compareBy<MailDisplayFolder> { FolderRoleBackend.displayRank(it.folder.type, it.isInTopGroup) }
            .thenBy(
                // #10718 use locale-sensitive ordering for folders
                Collator.getInstance().apply {
                    decomposition = Collator.CANONICAL_DECOMPOSITION
                },
            ) { it.folder.name }

    private fun getDisplayFolders(
        account: LegacyAccount,
        messageStore: MessageStore,
        outboxFolderId: Long,
        includeHiddenFolders: Boolean,
    ): List<MailDisplayFolder> {
        return messageStore.getDisplayFolders(
            includeHiddenFolders = includeHiddenFolders,
            outboxFolderId = outboxFolderId,
        ) { folder ->
            MailDisplayFolder(
                accountId = account.id,
                folder = Folder(
                    id = folder.id,
                    name = folder.name,
                    type = folder.takeIf { it.id == outboxFolderId }?.type
                        ?: FolderTypeMapper.folderTypeOf(account, folder.id),
                    isLocalOnly = folder.isLocalOnly,
                ),
                isInTopGroup = folder.isInTopGroup,
                unreadMessageCount = folder.unreadMessageCount,
                starredMessageCount = folder.starredMessageCount,
            )
        }.sortedWith(sortForDisplay)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getDisplayFoldersFlow(
        accountId: AccountId,
        includeHiddenFolders: Boolean,
    ): Flow<List<MailDisplayFolder>> {
        val assignments = accountManager.observeById(accountId).distinctUntilChangedBy { account ->
            account?.let { FolderRole.entries.map(it::configuredFolderId) }
        }
        return assignments.transformLatest { account ->
            if (account == null) {
                emit(emptyList<MailDisplayFolder>())
                return@transformLatest
            }

            val messageStore = messageStoreManager.getMessageStore(accountId)
            val outboxFolderId = outboxFolderManager.getOutboxFolderId(accountId)
            val changes = callbackFlow<Unit> {
                val folderStatusListener = object : SimpleMessagingListener() {
                    override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                        if (changedAccountId == accountId) trySend(Unit)
                    }
                }
                val settingsListener = FolderSettingsChangedListener { trySend(Unit) }
                try {
                    messagingController.addListener(folderStatusListener)
                    messageStore.addFolderSettingsChangedListener(settingsListener)
                    trySend(Unit)
                    awaitClose()
                } finally {
                    messageStore.removeFolderSettingsChangedListener(settingsListener)
                    messagingController.removeListener(folderStatusListener)
                }
            }.buffer(capacity = Channel.CONFLATED)
            emitAll(changes.map { getDisplayFolders(account, messageStore, outboxFolderId, includeHiddenFolders) })
        }.distinctUntilChanged().flowOn(ioDispatcher)
    }
}

interface DisplayFolderRepository {
    fun getDisplayFoldersFlow(accountId: AccountId, includeHiddenFolders: Boolean = false): Flow<List<MailDisplayFolder>>
}
