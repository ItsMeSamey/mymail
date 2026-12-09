package app.smallthings.email.legacy.storage.messages

import androidx.core.database.getLongOrNull
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.message.MessageHeaderParser
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.MessageNotFoundException
import java.util.Date
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider

internal class RetrieveMessageOperations(
    private val lockableDatabase: LockableDatabase,
    private val localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
) {

    fun getMessageServerId(messageId: Long): String? {
        return lockableDatabase.execute(false) { database ->
            database.query(
                "messages",
                arrayOf("uid"),
                "id = ?",
                arrayOf(messageId.toString()),
                null,
                null,
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                } else {
                    null
                }
            }
        }
    }

    fun getMessageServerIds(messageIds: Collection<Long>): Map<Long, String> {
        if (messageIds.isEmpty()) return emptyMap()

        return lockableDatabase.execute(false) { database ->
            val databaseIdToServerIdMapping = mutableMapOf<Long, String>()
            performChunkedOperation(
                arguments = messageIds,
                argumentTransformation = Long::toString,
            ) { selectionSet, selectionArguments ->
                database.query(
                    "messages",
                    arrayOf("id", "uid"),
                    "id $selectionSet",
                    selectionArguments,
                    null,
                    null,
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val databaseId = cursor.getLong(0)
                        val serverId = cursor.getString(1)

                        databaseIdToServerIdMapping[databaseId] = serverId
                    }
                }
            }

            databaseIdToServerIdMapping
        }
    }

    fun getMessageServerIds(folderId: Long): Set<String> {
        val localMessageUidPrefix = localMessageUidPrefixProvider.get()
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                "SELECT uid FROM messages" +
                    " WHERE empty = 0 AND deleted = 0 AND folder_id = ? AND uid NOT LIKE '$localMessageUidPrefix%'",
                arrayOf(folderId.toString()),
            ).use { cursor ->
                val result = mutableSetOf<String>()
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0)
                    result.add(uid)
                }
                result
            }
        }
    }

    fun isMessagePresent(folderId: Long, messageServerId: String): Boolean {
        return lockableDatabase.execute(false) { db ->
            db.query(
                "messages",
                arrayOf("id"),
                "folder_id = ? AND uid = ?",
                arrayOf(folderId.toString(), messageServerId),
                null,
                null,
                null,
            ).use { cursor ->
                cursor.moveToFirst()
            }
        }
    }

    fun getMessageFlags(folderId: Long, messageServerId: String): Set<Flag> =
        getMessageFlagsOrNull(folderId, messageServerId) ?: error("Couldn't read flags for $folderId:$messageServerId")

    fun getMessageFlagsOrNull(folderId: Long, messageServerId: String): Set<Flag>? {
        return lockableDatabase.execute(false) { db ->
            db.query(
                "messages",
                arrayOf("deleted", "read", "flagged", "answered", "forwarded", "flags"),
                "folder_id = ? AND uid = ?",
                arrayOf(folderId.toString(), messageServerId),
                null,
                null,
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null

                val deleted = cursor.getInt(0) == 1
                val read = cursor.getInt(1) == 1
                val flagged = cursor.getInt(2) == 1
                val answered = cursor.getInt(3) == 1
                val forwarded = cursor.getInt(4) == 1
                val flagsColumnValue = cursor.getString(5)

                val otherFlags = if (flagsColumnValue.isNullOrBlank()) {
                    emptySet()
                } else {
                    flagsColumnValue.split(',').map { Flag.valueOf(it) }
                }

                otherFlags
                    .toMutableSet()
                    .apply {
                        if (deleted) add(Flag.DELETED)
                        if (read) add(Flag.SEEN)
                        if (flagged) add(Flag.FLAGGED)
                        if (answered) add(Flag.ANSWERED)
                        if (forwarded) add(Flag.FORWARDED)
                    }
            }
        }
    }

    fun getDownloadFlags(folderId: Long, messageServerIds: List<String>): Array<LocalDownloadFlags?> {
        val result = arrayOfNulls<LocalDownloadFlags>(messageServerIds.size)
        if (messageServerIds.isEmpty()) return result
        // One SELECT owns its SQLite snapshot. Hold a transaction across pages when a request
        // exceeds the bind limit, so concurrent writes cannot split the folder plan.
        lockableDatabase.executeReadSnapshot(messageServerIds.size > DOWNLOAD_FLAGS_PAGE_SIZE) { db ->
            val liveFlags = mutableMapOf<String?, LocalDownloadFlags>()
            val deletedFlags = mutableMapOf<String?, LocalDownloadFlags>()
            val folder = folderId.toString()
            var start = 0
            while (start < messageServerIds.size) {
                val count = minOf(DOWNLOAD_FLAGS_PAGE_SIZE, messageServerIds.size - start)
                val args = Array(count + 1) { if (it == count) folder else messageServerIds[start + it] }
                val sql = if (count == DOWNLOAD_FLAGS_PAGE_SIZE) fullDownloadFlagsQuery else downloadFlagsQuery(count)
                db.rawQuery(sql, args).use { cursor ->
                    while (cursor.moveToNext()) {
                        val deleted = cursor.getInt(1) == 1
                        val cache = if (deleted) deletedFlags else liveFlags
                        val encoded = cursor.getString(2)
                        result[start + cursor.getInt(0)] = cache.getOrPut(encoded) {
                            val other = if (encoded.isNullOrBlank()) {
                                emptySet()
                            } else {
                                encoded.split(',').map(Flag::valueOf).toSet()
                            }
                            LocalDownloadFlags.from(other, deleted)
                        }
                    }
                }
                start += count
            }
        }
        return result
    }

    fun getAllMessagesAndEffectiveDates(folderId: Long): Map<String, Long?> {
        val localMessageUidPrefix = localMessageUidPrefixProvider.get()
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                "SELECT uid, date FROM messages" +
                    " WHERE empty = 0 AND deleted = 0 AND folder_id = ? AND uid NOT LIKE '$localMessageUidPrefix%'",
                arrayOf(folderId.toString()),
            ).use { cursor ->
                val result = mutableMapOf<String, Long?>()
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0)
                    val date = cursor.getLongOrNull(1)
                    result[uid] = date
                }
                result
            }
        }
    }

    fun getOldestMessageDate(folderId: Long): Date? {
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                "SELECT MIN(date) FROM messages WHERE folder_id = ?",
                arrayOf(folderId.toString()),
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val timestamp = cursor.getLong(0)
                    if (timestamp != 0L) Date(timestamp) else null
                } else {
                    null
                }
            }
        }
    }

    fun getHeaders(folderId: Long, messageServerId: String, headerNames: Set<String>? = null): List<Header> {
        return lockableDatabase.execute(false) { database ->
            database.rawQuery(
                "SELECT message_parts.header FROM messages" +
                    " LEFT JOIN message_parts ON (messages.message_part_id = message_parts.id)" +
                    " WHERE messages.folder_id = ? AND messages.uid = ?",
                arrayOf(folderId.toString(), messageServerId),
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw MessageNotFoundException(folderId, messageServerId)

                val headerBytes = cursor.getBlob(0)
                val lowercaseHeaderNames = headerNames?.let { names ->
                    buildSet(names.size) { for (name in names) add(name.lowercase()) }
                }

                val header = MimeHeader()
                MessageHeaderParser.parse(headerBytes.inputStream()) { name, value ->
                    if (lowercaseHeaderNames == null || name.lowercase() in lowercaseHeaderNames) {
                        header.addRawHeader(name, value)
                    }
                }

                header.headers
            }
        }
    }
}


private const val DOWNLOAD_FLAGS_PAGE_SIZE = 500
private val fullDownloadFlagsQuery by lazy { downloadFlagsQuery(DOWNLOAD_FLAGS_PAGE_SIZE) }

// Return input positions directly. The UID/folder index supplies the first stored row for
// each exact UID, including repeated requests and folders containing an old duplicate row.
private fun downloadFlagsQuery(count: Int): String = buildString {
    append("WITH requested(pos,uid) AS (VALUES ")
    for (index in 0 until count) {
        if (index != 0) append(',')
        append('(').append(index).append(",?)")
    }
    append(") SELECT r.pos,m.deleted,m.flags FROM requested r JOIN messages m ON m.id=(")
    append("SELECT id FROM messages WHERE uid=r.uid AND folder_id=? ORDER BY id LIMIT 1)")
}
