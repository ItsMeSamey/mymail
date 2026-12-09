package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.mailstore.LocalStore.MESSAGE_UID_VALIDITY_SQL
import android.database.Cursor
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.toDatabaseFolderType
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.feature.search.sql.SqlWhereClause

internal class RetrieveMessageListOperations(private val lockableDatabase: LockableDatabase) {

    fun <T> getMessages(
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        mapper: MessageMapper<out T?>,
    ): List<T> {
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                """
SELECT 
  messages.id AS id, 
  uid, 
  folder_id, 
  sender_list, 
  to_list, 
  cc_list, 
  date, 
  internal_date, 
  subject, 
  preview_type,
  preview, 
  read, 
  flagged, 
  answered, 
  forwarded, 
  attachment_count, 
  root,
  folders.type,
  $MESSAGE_UID_VALIDITY_SQL
FROM messages
JOIN threads ON (threads.message_id = messages.id)
LEFT JOIN FOLDERS ON (folders.id = messages.folder_id)
WHERE
  ($selection)
  AND empty = 0 AND deleted = 0
ORDER BY $sortOrder
                """,
                selectionArgs,
            ).use { cursor ->
                val cursorMessageAccessor = CursorMessageAccessor(cursor, includesThreadCount = false)
                buildList {
                    while (cursor.moveToNext()) {
                        val value = mapper.map(cursorMessageAccessor)
                        if (value != null) {
                            add(value)
                        }
                    }
                }
            }
        }
    }

    fun <T> getThreadedMessages(
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        mapper: MessageMapper<out T?>,
    ): List<T> {
        val orderBy = SqlWhereClause.addPrefixToSelection(
            AGGREGATED_MESSAGES_COLUMNS,
            "aggregated.",
            sortOrder,
        )

        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                """
WITH eligible_messages AS (
  SELECT
    messages.id AS message_id,
    threads.root AS thread_root,
    messages.date,
    messages.internal_date,
    messages.read,
    messages.flagged,
    messages.answered,
    messages.forwarded,
    messages.attachment_count
  FROM messages
  JOIN threads ON (threads.message_id = messages.id)
  JOIN folders ON (folders.id = messages.folder_id)
  WHERE ($selection) AND messages.empty = 0 AND messages.deleted = 0
),
aggregated AS (
  SELECT
    thread_root,
    MAX(date) AS date,
    MAX(internal_date) AS internal_date,
    MIN(read) AS read,
    MAX(flagged) AS flagged,
    MIN(answered) AS answered,
    MIN(forwarded) AS forwarded,
    SUM(attachment_count) AS attachment_count,
    COUNT(thread_root) AS thread_count
  FROM eligible_messages
  GROUP BY thread_root
)
SELECT
  messages.id AS id,
  uid,
  folder_id,
  sender_list,
  to_list,
  cc_list,
  aggregated.date AS date,
  aggregated.internal_date AS internal_date,
  subject,
  preview_type,
  preview,
  aggregated.read AS read,
  aggregated.flagged AS flagged,
  aggregated.answered AS answered,
  aggregated.forwarded AS forwarded,
  aggregated.attachment_count AS attachment_count,
  aggregated.thread_root AS root,
  folders.type,
  $MESSAGE_UID_VALIDITY_SQL,
  aggregated.thread_count AS thread_count
FROM aggregated
JOIN messages ON messages.id = (
  SELECT MAX(message_id)
  FROM eligible_messages
  WHERE thread_root = aggregated.thread_root AND date = aggregated.date
)
JOIN folders ON (folders.id = messages.folder_id)
ORDER BY $orderBy
                """,
                selectionArgs,
            ).use { cursor ->
                val cursorMessageAccessor = CursorMessageAccessor(cursor, includesThreadCount = true)
                buildList {
                    while (cursor.moveToNext()) {
                        val value = mapper.map(cursorMessageAccessor)
                        if (value != null) {
                            add(value)
                        }
                    }
                }
            }
        }
    }

    fun <T> getThread(threadId: Long, sortOrder: String, mapper: MessageMapper<out T?>): List<T> {
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                """
SELECT 
  messages.id AS id, 
  uid, 
  folder_id, 
  sender_list, 
  to_list, 
  cc_list, 
  date, 
  internal_date, 
  subject, 
  preview_type,
  preview, 
  read, 
  flagged, 
  answered, 
  forwarded, 
  attachment_count, 
  root,
  folders.type,
  $MESSAGE_UID_VALIDITY_SQL
FROM threads 
JOIN messages ON (messages.id = threads.message_id)
LEFT JOIN FOLDERS ON (folders.id = messages.folder_id)
WHERE
  root = ?
  AND empty = 0 AND deleted = 0
ORDER BY $sortOrder
                """,
                arrayOf(threadId.toString()),
            ).use { cursor ->
                val cursorMessageAccessor = CursorMessageAccessor(cursor, includesThreadCount = false)
                buildList {
                    while (cursor.moveToNext()) {
                        val value = mapper.map(cursorMessageAccessor)
                        if (value != null) {
                            add(value)
                        }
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
        get() = cursor.getLong(18)
    override val isInOutbox: Boolean
        get() = cursor.getString(17) == OUTBOX_TYPE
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
        get() {
            if (cursor.getType(9) != Cursor.FIELD_TYPE_STRING) return PreviewResult.error()
            return when (PreviewType.fromDatabaseValue(cursor.getString(9))) {
                PreviewType.NONE -> PreviewResult.none()
                PreviewType.TEXT -> if (cursor.getType(10) == Cursor.FIELD_TYPE_STRING) {
                    PreviewResult.text(cursor.getString(10))
                } else {
                    PreviewResult.error()
                }
                PreviewType.ENCRYPTED -> PreviewResult.encrypted()
                PreviewType.ERROR -> PreviewResult.error()
            }
        }
    override val isRead: Boolean
        get() = cursor.getInt(11) == 1
    override val isStarred: Boolean
        get() = cursor.getInt(12) == 1
    override val isAnswered: Boolean
        get() = cursor.getInt(13) == 1
    override val isForwarded: Boolean
        get() = cursor.getInt(14) == 1
    override val hasAttachments: Boolean
        get() = cursor.getInt(15) > 0
    override val threadRoot: Long
        get() = cursor.getLong(16)
    override val threadCount: Int
        get() = if (includesThreadCount) cursor.getInt(19) else 0
}

private val OUTBOX_TYPE = FolderType.OUTBOX.toDatabaseFolderType()

private val AGGREGATED_MESSAGES_COLUMNS = arrayOf(
    "date",
    "internal_date",
    "attachment_count",
    "read",
    "flagged",
    "answered",
    "forwarded",
)
