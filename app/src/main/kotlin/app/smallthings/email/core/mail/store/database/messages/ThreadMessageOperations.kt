package app.smallthings.email.legacy.storage.messages

import android.database.Cursor
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.sql.FolderSql
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.LockableDatabase

internal data class ThreadHeaders(
    val messageIdHeader: String?,
    val inReplyToHeader: String?,
    val referencesHeader: String?,
)

internal fun Message.toThreadHeaders(): ThreadHeaders {
    return ThreadHeaders(
        messageIdHeader = messageId,
        inReplyToHeader = getHeader("In-Reply-To").firstOrNull(),
        referencesHeader = getHeader("References").firstOrNull(),
    )
}

internal class CheckFolderOperations(private val lockableDatabase: LockableDatabase) {
    fun hasPushEnabledFolder(): Boolean = lockableDatabase.execute(false) { db ->
        db.rawQuery(FolderSql.HAS_PUSH.sql, null).use { it.moveToFirst() }
    }
}

internal class CreateFolderOperations(
    private val lockableDatabase: LockableDatabase,
    private val accountId: AccountId,
) {
    fun createFolders(folders: List<CreateFolderInfo>): Set<Long> = buildSet {
        lockableDatabase.execute(true) { db ->
            db.compileStatement(FolderSql.CREATE.sql).use { stmt ->
                fun bit(slot: Int, flag: Boolean) = stmt.bindLong(slot, if (flag) 1L else 0L)
                stmt.bindString(10, accountId.toString())
                for (folder in folders) {
                    val settings = folder.settings
                    stmt.bindString(1, LocalQuery.folderLabel(folder.name))
                    stmt.bindLong(2, settings.visibleLimit.toLong())
                    bit(3, settings.inTopGroup)
                    bit(4, settings.isSyncEnabled)
                    bit(5, settings.isPushEnabled)
                    bit(6, settings.isVisible)
                    bit(7, settings.isNotificationsEnabled)
                    stmt.bindString(8, folder.serverId)
                    stmt.bindString(9, folder.type.databaseValue)
                    val id = stmt.executeInsert()
                    if (id > 0L) add(id)
                }
            }
        }
    }
}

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

internal class KeyValueStoreOperations(private val lockableDatabase: LockableDatabase) {
    private fun <T> read(query: FolderSql, name: String, folder: Long?, read: (Cursor) -> T?): T? =
        lockableDatabase.execute(false) { db ->
            val args = if (folder == null) arrayOf(name) else arrayOf(name, folder.toString())
            db.rawQuery(query.sql, args).use { if (it.moveToFirst()) read(it) else null }
        }

    private fun write(query: FolderSql, vararg values: Any?) {
        lockableDatabase.execute(false) { db -> db.execSQL(query.sql, values) }
    }

    fun getExtraString(name: String) = read(FolderSql.ACCOUNT_TEXT, name, null) { it.getStringOrNull(0) }
    fun getExtraNumber(name: String) = read(FolderSql.ACCOUNT_NUMBER, name, null) { it.getLongOrNull(0) }
    fun setExtraString(name: String, value: String) = write(FolderSql.SET_ACCOUNT_TEXT, name, value)
    fun setExtraNumber(name: String, value: Long) = write(FolderSql.SET_ACCOUNT_NUMBER, name, value)

    fun getFolderExtraString(folderId: Long, name: String) =
        read(FolderSql.FOLDER_TEXT, name, folderId) { it.getStringOrNull(0) }
    fun getFolderExtraNumber(folderId: Long, name: String) =
        read(FolderSql.FOLDER_NUMBER, name, folderId) { it.getLongOrNull(0) }
    fun setFolderExtraString(folderId: Long, name: String, value: String?) =
        write(FolderSql.SET_FOLDER_TEXT, folderId, name, value)
    fun setFolderExtraNumber(folderId: Long, name: String, value: Long) =
        write(FolderSql.SET_FOLDER_NUMBER, folderId, name, value)
}

internal class UpdateMessageOperations(
    private val lockableDatabase: LockableDatabase,
    private val account: String,
) {
    fun clearNewMessageState() {
        lockableDatabase.execute<Unit>(true) { db ->
            check(ThreadHeaderBackend.notification(db, account, 5, true) == 2)
        }
    }
}
