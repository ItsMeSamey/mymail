package app.smallthings.email.feature.mail.folder.api

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType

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
