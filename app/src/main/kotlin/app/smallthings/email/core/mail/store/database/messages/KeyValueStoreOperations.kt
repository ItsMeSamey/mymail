package app.smallthings.email.legacy.storage.messages

import android.database.Cursor
import app.smallthings.email.feature.search.sql.FolderSql
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import app.smallthings.email.legacy.mailstore.LockableDatabase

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
