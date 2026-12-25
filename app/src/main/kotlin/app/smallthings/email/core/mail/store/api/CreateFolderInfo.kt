package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class CreateFolderInfo(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val settings: FolderSettings,
)

fun interface FolderMapper<T> {
    fun map(folder: FolderDetailsAccessor): T
}

interface FolderDetailsAccessor {
    val id: Long
    val serverId: String?
    val name: String
    val type: FolderType
    val isLocalOnly: Boolean
    val isInTopGroup: Boolean
    val isSyncEnabled: Boolean
    val isVisible: Boolean
    val isNotificationsEnabled: Boolean
    val isPushEnabled: Boolean
    val visibleLimit: Int
    val moreMessages: MoreMessages
    val lastChecked: Long?
    val unreadMessageCount: Int
    val starredMessageCount: Int

    fun serverIdOrThrow(): String
}

data class FolderSettings(
    val visibleLimit: Int,
    val isVisible: Boolean,
    val isSyncEnabled: Boolean,
    val isNotificationsEnabled: Boolean,
    val isPushEnabled: Boolean,
    val inTopGroup: Boolean,
)

object FolderTypeMapper {
    private val FolderType.bit get() = 1 shl (nativeRole - 1)

    fun folderTypeOf(account: LegacyAccount, folderId: Long): FolderType =
        FolderRoleBackend.assignedType(matches(account, folderId), forTitle = false)

    internal fun titleTypeOf(account: LegacyAccount, folderId: Long, isOutbox: Boolean): FolderType {
        val local = if (isOutbox) FolderType.OUTBOX.bit else 0
        return FolderRoleBackend.assignedType(matches(account, folderId) or local, forTitle = true)
    }

    private fun matches(account: LegacyAccount, id: Long): Int {
        var mask = 0
        if (id == account.inboxFolderId) mask = mask or FolderType.INBOX.bit
        if (id == account.archiveFolderId) mask = mask or FolderType.ARCHIVE.bit
        if (id == account.draftsFolderId) mask = mask or FolderType.DRAFTS.bit
        if (id == account.sentFolderId) mask = mask or FolderType.SENT.bit
        if (id == account.spamFolderId) mask = mask or FolderType.SPAM.bit
        if (id == account.trashFolderId) mask = mask or FolderType.TRASH.bit
        return mask
    }
}

@Suppress("TooManyFunctions")
class ListenableMessageStore(
    private val messageStore: MessageStore,
    mainImmediateDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : MessageStore by messageStore {
    private val scope = CoroutineScope(SupervisorJob() + mainImmediateDispatcher)
    private val folderSettingsListener = CopyOnWriteArraySet<FolderSettingsChangedListener>()

    override fun createFolders(folders: List<CreateFolderInfo>): Set<Long> {
        return messageStore.createFolders(folders).also {
            notifyFolderSettingsChanged()
        }
    }

    override fun deleteFolders(folderServerIds: List<String>) {
        messageStore.deleteFolders(folderServerIds)
        notifyFolderSettingsChanged()
    }

    override fun updateFolderSettings(folderDetails: FolderDetails) {
        messageStore.updateFolderSettings(folderDetails)
        notifyFolderSettingsChanged()
    }

    override fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? = messageStore.setFolderSettingIfCurrent(folderId, revision, setting, value, admit).also {
        if (it?.changed == true) notifyFolderSettingsChanged()
    }

    override fun patchFolderSettings(patch: PartialUpdatableFolderDetails): Boolean =
        messageStore.patchFolderSettings(patch).also { if (it) notifyFolderSettingsChanged() }

    override fun setPushEnabled(folderId: Long, enable: Boolean) {
        messageStore.setPushEnabled(folderId, enable)
        notifyFolderSettingsChanged()
    }

    override fun setPushDisabled() {
        messageStore.setPushDisabled()
        notifyFolderSettingsChanged()
    }

    fun addFolderSettingsChangedListener(listener: FolderSettingsChangedListener) {
        folderSettingsListener.add(listener)
    }

    fun removeFolderSettingsChangedListener(listener: FolderSettingsChangedListener) {
        folderSettingsListener.remove(listener)
    }

    private fun notifyFolderSettingsChanged() {
        scope.launch {
            for (listener in folderSettingsListener) {
                listener.onFolderSettingsChanged()
            }
        }
    }
}

fun interface FolderSettingsChangedListener {
    suspend fun onFolderSettingsChanged()
}

fun interface MessageListChangedListener {
    fun onMessageListChanged()
}

interface MessageListRepository {
    fun addListener(listener: MessageListChangedListener)
    fun addListener(accountId: AccountId, listener: MessageListChangedListener)
    fun removeListener(listener: MessageListChangedListener)
    fun notifyMessageListChanged(accountId: AccountId)

    fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<T>): List<T>
}

fun interface MessageMapper<T> {
    fun map(message: MessageDetailsAccessor): T
}

interface MessageDetailsAccessor {
    val id: Long
    val uidValidity: Long
    val messageServerId: String
    val folderId: Long
    val isInOutbox: Boolean
    val fromAddresses: List<Address>
    val toAddresses: List<Address>
    val ccAddresses: List<Address>
    val messageDate: Long
    val internalDate: Long
    val subject: String?
    val preview: PreviewResult
    val isRead: Boolean
    val isStarred: Boolean
    val isAnswered: Boolean
    val isForwarded: Boolean
    val hasAttachments: Boolean
    val threadRoot: Long
    val threadCount: Int
}

interface MessageStoreFactory {
    fun create(accountId: AccountId): ListenableMessageStore
}

class MessageStoreManager(
    private val messageStoreFactory: MessageStoreFactory,
) {
    private val messageStores = ConcurrentHashMap<AccountId, ListenableMessageStore>()

    fun getMessageStore(accountId: AccountId): ListenableMessageStore {
        return messageStores.getOrPut(accountId) { messageStoreFactory.create(accountId) }
    }

    fun removeMessageStore(id: AccountId) {
        messageStores.remove(id)
    }
}

data class SaveMessageData(
    val message: Message,
    val subject: String?,
    val date: Long,
    val internalDate: Long,
    val downloadState: MessageDownloadState,
    val attachmentCount: Int,
    val previewResult: PreviewResult,
    val textForSearchIndex: String? = null,
    val encryptionType: String?,
)
