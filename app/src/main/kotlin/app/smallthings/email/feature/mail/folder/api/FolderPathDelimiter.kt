package app.smallthings.email.feature.mail.folder.api

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.piisafe.annotation.PiiSafe

public typealias FolderPathDelimiter = String

public const val FOLDER_DEFAULT_PATH_DELIMITER: String = "/"

@PiiSafe.HasPii
public data class Folder(
    val id: Long,
    @get:PiiSafe.Mask
    val name: String,
    val type: FolderType,
    val isLocalOnly: Boolean,
)

@PiiSafe.HasPii
public data class FolderDetails(
    override val folder: Folder,
    override val isInTopGroup: Boolean,
    override val isSyncEnabled: Boolean,
    override val isVisible: Boolean,
    override val isNotificationsEnabled: Boolean,
    override val isPushEnabled: Boolean,
) : BaseFolderDetails<Folder>

@PiiSafe.HasPii
public data class RemoteFolderDetails(
    override val folder: RemoteFolder,
    override val isInTopGroup: Boolean,
    override val isSyncEnabled: Boolean,
    override val isVisible: Boolean,
    override val isNotificationsEnabled: Boolean,
    override val isPushEnabled: Boolean,
) : BaseFolderDetails<RemoteFolder>

public sealed interface BaseFolderDetails<TFolder> {
    public val folder: TFolder
    public val isInTopGroup: Boolean
    public val isSyncEnabled: Boolean
    public val isVisible: Boolean
    public val isNotificationsEnabled: Boolean
    public val isPushEnabled: Boolean
}

@JvmInline
public value class FolderServerId(public val serverId: String)

@PiiSafe.HasPii
public data class RemoteFolder(
    val id: Long,
    @get:PiiSafe.Mask
    val serverId: String,
    @get:PiiSafe.Mask
    val name: String,
    val type: FolderType,
)

public enum class SpecialFolderSelection {
    AUTOMATIC,
    MANUAL,
}

// TODO move to ???
public interface SpecialFolderUpdater {
    /**
     * Updates all account's special folders. If POP3, only Inbox is updated.
     */
    public fun updateSpecialFolders()

    /**
     * Updates all account's special folders synchronously. If POP3, only Inbox is updated.
     */
    public fun updateSpecialFoldersSync()

    /** Capture the account lifetime before the server catalog is applied. */
    public fun beginFolderRefresh(): suspend () -> Unit = { updateSpecialFoldersSync() }

    public fun setSpecialFolder(type: FolderType, folderId: Long?, selection: SpecialFolderSelection)

    /** Persists the selection in the caller's coroutine and propagates any write failure. */
    public suspend fun setSpecialFolderAndAwait(type: FolderType, folderId: Long?, selection: SpecialFolderSelection)

    public interface Factory {
        public fun create(accountId: AccountId): SpecialFolderUpdater
    }
}
