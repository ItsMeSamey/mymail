package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.legacy.mailstore.LockableDatabase

internal class DeleteFolderOperations(
    private val lockableDatabase: LockableDatabase,
    private val attachmentFileManager: AttachmentFileManager,
) {
    fun deleteFolders(folderServerIds: List<String>) {
        lockableDatabase.execute(true) { db ->
            for (folderServerId in folderServerIds) {
                ThreadHeaderBackend.removeRemoteFolder(db, folderServerId) { part ->
                    lockableDatabase.retireMessagePartFile(part) { attachmentFileManager.deleteFile(part) }
                }
            }
        }
    }
}
