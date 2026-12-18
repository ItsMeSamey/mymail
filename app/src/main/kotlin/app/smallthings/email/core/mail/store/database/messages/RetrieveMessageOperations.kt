package app.smallthings.email.legacy.storage.messages

import androidx.core.database.getLongOrNull
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.mail.Header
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

    fun getMessageServerId(messageId: Long): String? = lockableDatabase.execute(false) { db ->
        db.rawQuery(LocalQuery.messageUid, arrayOf(messageId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    fun getMessageServerIds(messageIds: Collection<Long>): Map<Long, String> {
        if (messageIds.isEmpty()) return emptyMap()
        return lockableDatabase.execute(false) { db ->
            val result = mutableMapOf<Long, String>()
            performChunkedOperation(messageIds, Long::toString) { args ->
                db.rawQuery(LocalQuery.statement(31, args.size.toString()), args).use {
                    while (it.moveToNext()) result[it.getLong(0)] = it.getString(1)
                }
            }
            result
        }
    }

    private fun liveArgs(folderId: Long) = arrayOf(folderId.toString(), localMessageUidPrefixProvider.get() + "%")

    fun getMessageServerIds(folderId: Long): Set<String> = lockableDatabase.execute(false) { db ->
        db.rawQuery(LocalQuery.serverUids, liveArgs(folderId)).use {
            buildSet { while (it.moveToNext()) add(it.getString(0)) }
        }
    }

    fun isMessagePresent(folderId: Long, messageServerId: String): Boolean = lockableDatabase.execute(false) { db ->
        db.rawQuery(LocalQuery.present, arrayOf(folderId.toString(), messageServerId)).use { it.moveToFirst() }
    }

    fun getMessageFlags(folderId: Long, messageServerId: String): Set<Flag> =
        getMessageFlagsOrNull(folderId, messageServerId) ?: error("Couldn't read flags for $folderId:$messageServerId")

    fun getMessageFlagsOrNull(folderId: Long, messageServerId: String): Set<Flag>? =
        lockableDatabase.execute(false) { db ->
            db.rawQuery(LocalQuery.storedFlags, arrayOf(folderId.toString(), messageServerId)).use {
                if (!it.moveToFirst()) null else LocalQuery.readFlags(it.getString(0), it.getInt(1))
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
                            LocalQuery.downloadState(encoded, if (deleted) 1 else 0)
                        }
                    }
                }
                start += count
            }
        }
        return result
    }

    fun getAllMessagesAndEffectiveDates(folderId: Long): Map<String, Long?> = lockableDatabase.execute(false) { db ->
        db.rawQuery(LocalQuery.effectiveDates, liveArgs(folderId)).use {
            buildMap { while (it.moveToNext()) put(it.getString(0), it.getLongOrNull(1)) }
        }
    }

    fun getOldestMessageDate(folderId: Long): Date? = lockableDatabase.execute(false) { db ->
        db.rawQuery(LocalQuery.oldest, arrayOf(folderId.toString())).use {
            if (it.moveToFirst()) it.getLong(0).takeUnless { date -> date == 0L }?.let(::Date) else null
        }
    }

    fun getHeaders(folderId: Long, messageServerId: String): List<Header> =
        readStoredHeader(folderId, messageServerId, MessageHeaderParser::storedValues)

    fun getMessageDetailFields(folderId: Long, messageServerId: String): Array<String?> =
        readStoredHeader(folderId, messageServerId, MessageHeaderParser::storedDetails)

    private fun <T> readStoredHeader(folderId: Long, uid: String, decode: (ByteArray) -> T): T =
        lockableDatabase.execute(false) { db ->
            db.rawQuery(LocalQuery.headers, arrayOf(folderId.toString(), uid)).use { cursor ->
                if (!cursor.moveToFirst()) throw MessageNotFoundException(folderId, uid)
                val headerBytes = cursor.getBlob(0)
                decode(headerBytes)
            }
        }

}


private const val DOWNLOAD_FLAGS_PAGE_SIZE = 500
private val fullDownloadFlagsQuery by lazy { downloadFlagsQuery(DOWNLOAD_FLAGS_PAGE_SIZE) }

// Return input positions directly. The UID/folder index supplies the first stored row for
// each exact UID, including repeated requests and folders containing an old duplicate row.
internal fun downloadFlagsQuery(count: Int, refresh: Boolean = false): String =
    LocalQuery.statement(if (refresh) 29 else 28, count.toString())
