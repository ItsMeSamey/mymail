package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.backend.api.PollFlags
import app.smallthings.email.core.common.exception.MessagingException

private val fullFlagRefresh by lazy { downloadFlagsQuery(PollFlags.LIMIT, refresh = true) }

internal val SPECIAL_FLAGS = setOf(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED)

internal class FlagMessageOperations(private val lockableDatabase: LockableDatabase) {

    fun setFlag(messageIds: Collection<Long>, flag: Flag, set: Boolean) {
        require(messageIds.isNotEmpty()) { "'messageIds' must not be empty" }

        if (flag !in SPECIAL_FLAGS) throw UnsupportedOperationException("not implemented")
        lockableDatabase.execute(true) { db ->
            performChunkedOperation(messageIds, Long::toString) { args ->
                db.compileStatement(LocalQuery.statement(40, args.size.toString(), flag.name)).use { stmt ->
                    stmt.bindLong(1, if (set) 1L else 0L)
                    for (i in args.indices) stmt.bindString(i + 2, args[i])
                    stmt.executeUpdateDelete()
                }
            }
        }
    }

    internal fun readFlagSnapshots(cursor: android.database.Cursor, page: PollFlags, rows: LongArray): LongArray {
        // In the legacy eight-column projection column 2 was a message ID, not a snapshot.
        if (cursor.columnCount != 3) throw MessagingException("Invalid flag projection")
        val ids = LongArray(rows.size)
        while (cursor.moveToNext()) {
            val i = cursor.getInt(0)
            page.observe(rows, i, cursor.getLong(2))
            if (!cursor.isNull(1)) ids[i] = cursor.getLong(1)
        }
        return ids
    }

    fun applyPollFlags(folderId: Long, page: PollFlags): Boolean = page.publish { rows ->
        lockableDatabase.execute(true) { db ->
            val n = rows.size
            val sql = if (n == PollFlags.LIMIT) fullFlagRefresh else downloadFlagsQuery(n, refresh = true)
            val args = Array(n + 2) { i ->
                when (i) {
                    n -> folderId.toString()
                    n + 1 -> page.folder
                    else -> page.ids[i]
                }
            }
            val ids = db.rawQuery(sql, args).use { readFlagSnapshots(it, page, rows) }
            if (!page.plan(rows)) return@execute false
            db.compileStatement(LocalQuery.publishFlags).use { update ->
                update.bindLong(7, folderId)
                for (i in rows.indices) {
                    val bits = rows[i]
                    if (bits < 0) continue
                    for (column in 0..4) update.bindLong(column + 1, (bits shr column) and 1L)
                    update.bindLong(6, ids[i])
                    update.bindString(8, page.ids[i])
                    if (update.executeUpdateDelete() != 1) throw MessagingException("Flag message changed")
                }
            }
            true
        }
    }

    fun setMessageFlag(folderId: Long, messageServerId: String, flag: Flag, set: Boolean) {
        val column = flag == Flag.DELETED || flag in SPECIAL_FLAGS
        lockableDatabase.execute(!column) { db ->
            if (column) {
                db.execSQL(LocalQuery.statement(39, extra = flag.name), arrayOf<Any>(if (set) 1 else 0, folderId, messageServerId))
            } else {
                val flags = db.rawQuery(LocalQuery.currentFlags, arrayOf(folderId.toString(), messageServerId)).use {
                    check(it.moveToFirst()) { "Message not found $folderId:$messageServerId" }
                    LocalQuery.changeFlags(it.getString(0), flag, set)
                }
                db.execSQL(LocalQuery.updateFlags, arrayOf<Any>(flags, folderId, messageServerId))
            }
        }
    }
}
