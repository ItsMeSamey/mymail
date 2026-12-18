package app.smallthings.email.legacy.storage.messages

import android.database.Cursor
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.feature.search.sql.MessageRowsQuery

internal class RetrieveMessageListOperations(private val lockableDatabase: LockableDatabase) {
    fun <T> getMessageRows(query: MessageRowsQuery, mapper: MessageMapper<out T?>): List<T> {
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(query.sql, query.arguments).use { cursor ->
                val row = CursorMessageAccessor(cursor, includesThreadCount = query.grouped)
                buildList {
                    val visibleLimit = query.visibleLimit
                    while ((visibleLimit == null || size < visibleLimit) && cursor.moveToNext()) {
                        val value = mapper.map(row)
                        if (value != null) add(value)
                    }
                }
            }
        }
    }
}

private class CursorMessageAccessor(val cursor: Cursor, val includesThreadCount: Boolean) : MessageDetailsAccessor {
    override val id: Long
        get() = cursor.getLong(0)
    override val messageServerId: String
        get() = cursor.getString(1)
    override val folderId: Long
        get() = cursor.getLong(2)
    override val uidValidity: Long
        get() = cursor.getLong(17)
    override val isInOutbox: Boolean
        get() = cursor.getString(16) == OUTBOX_TYPE
    override val fromAddresses: List<Address>
        get() = Address.unpack(cursor.getString(3)).toList()
    override val toAddresses: List<Address>
        get() = Address.unpack(cursor.getString(4)).toList()
    override val ccAddresses: List<Address>
        get() = Address.unpack(cursor.getString(5)).toList()
    override val messageDate: Long
        get() = cursor.getLong(6)
    override val internalDate: Long
        get() = cursor.getLong(7)
    override val subject: String?
        get() = cursor.getString(8)
    override val preview: PreviewResult
        get() = when (LocalQuery.previewType(cursor, 9)) {
            PreviewType.NONE -> PreviewResult.none()
            PreviewType.TEXT -> PreviewResult.text(cursor.getString(9))
            PreviewType.ENCRYPTED -> PreviewResult.encrypted()
            PreviewType.ERROR -> PreviewResult.error()
        }
    override val isRead: Boolean
        get() = cursor.getInt(10) == 1
    override val isStarred: Boolean
        get() = cursor.getInt(11) == 1
    override val isAnswered: Boolean
        get() = cursor.getInt(12) == 1
    override val isForwarded: Boolean
        get() = cursor.getInt(13) == 1
    override val hasAttachments: Boolean
        get() = cursor.getInt(14) > 0
    override val threadRoot: Long
        get() = cursor.getLong(15)
    override val threadCount: Int
        get() = if (includesThreadCount) cursor.getInt(18) else 0
}

private val OUTBOX_TYPE = FolderType.OUTBOX.databaseValue
