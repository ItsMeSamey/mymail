package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.legacy.mailstore.LockableDatabase

internal class DeleteMessageOperations(
    private val lockableDatabase: LockableDatabase,
    private val attachmentFileManager: AttachmentFileManager,
) {
    fun destroyMessages(folderId: Long, messageServerIds: Collection<String>) {
        for (uid in messageServerIds) {
            lockableDatabase.execute(true) { db ->
                ThreadHeaderBackend.removeByUid(db, folderId, uid) { part ->
                    lockableDatabase.retireMessagePartFile(part) { attachmentFileManager.deleteFile(part) }
                }
            }
        }
    }
}
