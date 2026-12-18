package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.search.sql.FolderSql

internal class CheckFolderOperations(private val lockableDatabase: LockableDatabase) {
    fun hasPushEnabledFolder(): Boolean = lockableDatabase.execute(false) { db ->
        db.rawQuery(FolderSql.HAS_PUSH.sql, null).use { it.moveToFirst() }
    }
}
