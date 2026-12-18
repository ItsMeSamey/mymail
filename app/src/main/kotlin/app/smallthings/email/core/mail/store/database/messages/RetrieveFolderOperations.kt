package app.smallthings.email.legacy.storage.messages

import android.database.Cursor
import androidx.core.database.getLongOrNull
import app.smallthings.email.compat.core.android.common.database.map
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.legacy.mailstore.FolderNotFoundException
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.sql.SqlWhereClause
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.feature.search.sql.FolderSql
import app.smallthings.email.compat.legacy.mailstore.AccountCountScope
import app.smallthings.email.compat.legacy.message.controller.MessageCounts

internal class RetrieveFolderOperations(private val lockableDatabase: LockableDatabase) {
    fun <T> getFolder(folderId: Long, mapper: FolderMapper<T>): T? =
        one(FolderSql.BY_ID, folderId.toString(), mapper)

    fun <T> getFolder(folderServerId: String, mapper: FolderMapper<T>): T? =
        one(FolderSql.BY_SERVER, folderServerId, mapper)

    private fun <T> one(query: FolderSql, key: String, mapper: FolderMapper<T>): T? =
        lockableDatabase.execute(false) { db ->
            db.rawQuery(query.sql, arrayOf(key)).use {
                if (it.moveToFirst()) mapper.map(CursorFolderAccessor(it)) else null
            }
        }

    fun <T> getFolders(excludeLocalOnly: Boolean = false, mapper: FolderMapper<T>): List<T> =
        rows(if (excludeLocalOnly) FolderSql.REMOTE.sql else FolderSql.ALL.sql, null, mapper)

    fun getPushFolders(): List<RemoteFolder> = lockableDatabase.execute(false) { db ->
        db.rawQuery(FolderSql.REMOTE_PUSH.sql, null).use { cursor ->
            val row = CursorFolderAccessor(cursor)
            buildList {
                while (cursor.moveToNext()) {
                    // Preserve validation order even when the native projection skips the row.
                    val id = row.id
                    val serverId = row.serverIdOrThrow()
                    val name = row.name
                    val type = row.type
                    if (cursor.getInt(4) == 1) add(RemoteFolder(id, serverId, name, type))
                }
            }
        }
    }

    fun <T> getDisplayFolders(includeHiddenFolders: Boolean, outboxFolderId: Long?, mapper: FolderMapper<T>): List<T> =
        rows(if (includeHiddenFolders) LocalQuery.allFolders else LocalQuery.visibleFolders,
            arrayOf((outboxFolderId ?: 0L).toString()), mapper)

    private fun <T> rows(sql: String, args: Array<String>?, mapper: FolderMapper<T>): List<T> =
        lockableDatabase.execute(false) { db ->
            db.rawQuery(sql, args).use { cursor ->
                val accessor = CursorFolderAccessor(cursor)
                cursor.map { mapper.map(accessor) }
            }
        }

    fun getFolderId(folderServerId: String): Long? = lockableDatabase.execute(false) { db ->
        db.rawQuery(FolderSql.ID.sql, arrayOf(folderServerId)).use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    fun getFolderServerId(folderId: Long): String? = lockableDatabase.execute(false) { db ->
        db.rawQuery(FolderSql.SERVER.sql, arrayOf(folderId.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun getMessageCount(folderId: Long) = count(folderId, LocalQuery.folderCount)
    fun getUnreadMessageCount(folderId: Long) = count(folderId, LocalQuery.folderUnread)

    private fun count(folderId: Long, sql: String): Int = lockableDatabase.execute(false) { db ->
        db.rawQuery(sql, arrayOf(folderId.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun getMessageCounts(
        conditions: SearchConditionTreeNode?, account: AccountCountScope? = null, unifiedFolderId: Long? = null,
    ): MessageCounts {
        val sql: String
        val args: Array<String>
        if (account == null) {
            val plan = SqlWhereClause.Builder().withConditions(conditions).withinUnifiedFolder(unifiedFolderId).counts()
            sql = plan.selection
            args = plan.selectionArgs.toTypedArray()
        } else {
            require(conditions == null && unifiedFolderId == null)
            sql = LocalQuery.accountCounts
            // Never bind SQL NULL in NOT IN. Repeating the required outbox ID
            // is inert, and the empty text sentinel matches no integer inbox ID.
            val outbox = account.outbox
            args = arrayOf(
                account.inbox?.toString().orEmpty(), outbox.toString(), (account.trash ?: outbox).toString(),
                (account.drafts ?: outbox).toString(), (account.spam ?: outbox).toString(), (account.sent ?: outbox).toString(),
            )
        }
        return lockableDatabase.execute(false) { db ->
            db.rawQuery(sql, args).use { cursor ->
                check(cursor.moveToFirst())
                MessageCounts(cursor.getInt(0), cursor.getInt(1))
            }
        }
    }

    fun hasMoreMessages(folderId: Long): MoreMessages {
        return getFolder(folderId) { it.moreMessages } ?: throw FolderNotFoundException(folderId)
    }
}

private class CursorFolderAccessor(val cursor: Cursor) : FolderDetailsAccessor {
    override val id: Long
        get() = cursor.getLong(0)

    override val name: String
        get() = cursor.getString(1)

    override val type: FolderType
        get() = FolderType.fromDatabaseValue(cursor.getString(2))

    override val serverId: String?
        get() = cursor.getString(3)

    override val isLocalOnly: Boolean
        get() = cursor.getInt(4) == 1

    override val isInTopGroup: Boolean
        get() = cursor.getInt(5) == 1

    override val isSyncEnabled: Boolean
        get() = cursor.getInt(6) == 1

    override val isVisible: Boolean
        get() = cursor.getInt(7) == 1

    override val isNotificationsEnabled: Boolean
        get() = cursor.getInt(8) == 1

    override val isPushEnabled: Boolean
        get() = cursor.getInt(9) == 1

    override val visibleLimit: Int
        get() = cursor.getInt(10)

    override val moreMessages: MoreMessages
        get() = MoreMessages.fromDatabaseName(cursor.getString(11))

    override val lastChecked: Long?
        get() = cursor.getLongOrNull(12)

    override val unreadMessageCount: Int
        get() = cursor.getInt(13)

    override val starredMessageCount: Int
        get() = cursor.getInt(14)

    override fun serverIdOrThrow(): String {
        return serverId ?: error("No server ID found for folder '$name' ($id)")
    }
}
