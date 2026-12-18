package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot
import app.smallthings.email.compat.legacy.mailstore.FolderSettingWrite
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.feature.search.sql.FolderSql
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails

internal class UpdateFolderOperations(private val lockableDatabase: LockableDatabase, private val account: String) {
    private fun write(query: FolderSql, vararg data: Any?) {
        lockableDatabase.execute(false) { db -> db.execSQL(query.sql, data) }
    }

    fun changeFolder(folderServerId: String, name: String, type: FolderType) =
        write(FolderSql.CHANGE, LocalQuery.folderLabel(name), type.databaseValue, folderServerId)

    fun updateFolderSettings(folderDetails: FolderDetails) = with(folderDetails) {
        write(FolderSql.SETTINGS, isInTopGroup, isSyncEnabled, isVisible, isNotificationsEnabled, isPushEnabled, folder.id)
    }

    fun folderSettingSnapshot(folderId: Long) = lockableDatabase.execute(false) { db -> db.snapshot(folderId) }

    private fun SQLiteDatabase.snapshot(folderId: Long): FolderSettingSnapshot? =
        rawQuery(FolderSql.SNAPSHOT.sql, arrayOf(folderId.toString())).use { row ->
            if (!row.moveToFirst()) return@use null
            FolderSettingSnapshot(row.getString(0), buildMap {
                for (i in 0 until row.getInt(1)) put(FolderSetting.entries[i], row.getInt(i + 2) != 0)
            })
        }

    fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? {
        // ListenableMessageStore publishes on return; this operation owns the transaction it reports.
        check(!lockableDatabase.execute(false) { it.inTransaction() })
        return lockableDatabase.execute(true) { db ->
            val current = db.snapshot(folderId) ?: return@execute null
            if (current.revision != revision || setting !in current.values) return@execute null
            admit()
            if (current.values.getValue(setting) == value) return@execute FolderSettingWrite(current, false)
            db.compileStatement(LocalQuery.statement(44, setting.name)).use { stmt ->
                stmt.bindLong(1, if (value) 1L else 0L)
                stmt.bindLong(2, folderId)
                stmt.bindString(3, revision)
                check(stmt.executeUpdateDelete() == 1) { "Folder changed during admission" }
            }
            val updated = checkNotNull(db.snapshot(folderId))
            check(updated.revision != revision && updated.values[setting] == value)
            FolderSettingWrite(updated, true)
        }
    }

    fun patchFolderSettings(patch: PartialUpdatableFolderDetails): Boolean = with(patch) {
        if (inTopGroup == null && syncEnabled == null && visible == null &&
            notificationsEnabled == null && isPushEnabled == null
        ) return@with false

        lockableDatabase.execute(false) { db ->
            // The listener publishes after this implicit transaction, never inside an outer one.
            check(!db.inTransaction())
            db.compileStatement(FolderSql.PATCH.sql).use { statement ->
                fun bind(index: Int, value: Boolean?) {
                    if (value == null) statement.bindNull(index) else statement.bindLong(index, if (value) 1L else 0L)
                }
                bind(1, inTopGroup)
                bind(2, syncEnabled)
                bind(3, visible)
                bind(4, notificationsEnabled)
                bind(5, isPushEnabled)
                statement.bindLong(6, folderId)
                statement.bindString(7, account)
                check(statement.executeUpdateDelete() == 1) { "Folder not available" }
                true
            }
        }
    }

    fun setPushEnabled(folderId: Long, enable: Boolean) = write(FolderSql.PUSH, enable, folderId)
    fun setMoreMessages(folderId: Long, moreMessages: MoreMessages) = write(FolderSql.MORE, moreMessages.databaseName, folderId)
    fun recordSync(folderId: Long, timestamp: Long, status: String?) = write(FolderSql.CHECKPOINT, timestamp, status, folderId)
    fun setStatus(folderId: Long, status: String?) = write(FolderSql.STATUS, status, folderId)
    fun setVisibleLimit(folderId: Long, visibleLimit: Int) = write(FolderSql.LIMIT, visibleLimit, folderId)
    fun setPushDisabled() = write(FolderSql.NO_PUSH)
}
