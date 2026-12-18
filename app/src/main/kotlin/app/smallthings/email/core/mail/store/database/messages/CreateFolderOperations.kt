package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.feature.search.sql.FolderSql
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.account.AccountId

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
