package app.smallthings.email.legacy.backend.pop3

import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.store.pop3.Pop3Folder

internal class CommandRefreshFolderList(private val backendStorage: BackendStorage) {
    fun refreshFolderList() {
        val folderServerIds = backendStorage.getFolderServerIds()
        // Creating the row and publishing the account are separate writes.
        // Always retry completion, even after an earlier close failed.
        backendStorage.updateFolders {
            if (Pop3Folder.INBOX !in folderServerIds) {
                val inbox = FolderInfo(Pop3Folder.INBOX, Pop3Folder.INBOX, FolderType.INBOX)
                createFolders(listOf(inbox))
            }
        }
    }
}
