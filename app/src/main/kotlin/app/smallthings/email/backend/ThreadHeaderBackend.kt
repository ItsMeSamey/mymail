package app.smallthings.email.backend

import android.database.sqlite.SQLiteDatabase
import java.util.function.BiFunction
import java.util.function.Consumer
import java.util.function.LongBinaryOperator
import java.util.function.LongConsumer

private typealias ThreadSql = BiFunction<String, Array<String>, LongArray>

internal object ThreadHeaderBackend {
    /** Scan all IDs in the first input. For store threading, append the first reply ID if not already present. */
    fun messageIds(references: String?, inReplyTo: String? = null): List<String> {
        if (references.isNullOrEmpty() && inReplyTo.isNullOrEmpty()) return emptyList()
        MailNativeLibrary.load()
        val ranges = spans(references, inReplyTo)
        return List(ranges.size / 2) { index ->
            val start = ranges[index * 2]
            val end = ranges[index * 2 + 1]
            if (start < 0) inReplyTo!!.substring(start.inv(), end) else references!!.substring(start, end)
        }
    }

    private external fun spans(references: String?, inReplyTo: String?): IntArray

    fun reconcile(db: SQLiteDatabase, folder: Long, id: String?, refs: String?, reply: String?): LongArray {
        MailNativeLibrary.load()
        return reconcileV1(adapter(db), folder, id, refs, reply)
    }

    fun transfer(
        db: SQLiteDatabase, folder: Long, copy: Boolean,
        mid: String?, refs: String?, reply: String?, writer: LongBinaryOperator,
    ): Long {
        MailNativeLibrary.load()
        return transferV1(adapter(db), folder, copy, mid, refs, reply, writer)
    }

    private external fun transferV1(
        db: ThreadSql, folder: Long, copy: Boolean,
        mid: String?, refs: String?, reply: String?, writer: LongBinaryOperator,
    ): Long

    fun storeParts(replace: Long, sink: Consumer<LongArray>): Long {
        MailNativeLibrary.load()
        return storePartsV1(replace, sink)
    }

    private external fun storePartsV1(replace: Long, sink: Consumer<LongArray>): Long

    // storePartsV1 already loaded the library before registration.
    @Throws(java.io.IOException::class)
    external fun installPartV2(source: String, directory: String, part: Long, previous: Long): Long
    external fun settlePartsV2(ticket: Long, rollback: Boolean, chain: Boolean): Int

    enum class Source(val code: Int) { SERVER(0), LOCAL(1), SEARCH(2), DOWNLOAD(3) }

    fun save(
        db: SQLiteDatabase, folder: Long, source: Source, uid: String?, id: Long, part: Long,
        mid: String?, refs: String?, reply: String?, indexed: Boolean,
        files: LongConsumer, writer: LongBinaryOperator,
    ): Long {
        MailNativeLibrary.load()
        check(db.inTransaction())
        return saveV1(adapter(db), folder, source.code, uid, id, part, mid, refs, reply, indexed, files, writer)
    }

    const val WRITE_INDEX = 4L
    fun saveSql(operation: Long): String = saveStatements[operation.toInt()]
    private val saveStatements by lazy { Array(5) { checkNotNull(saveStatementV1(it)) } }

    private external fun saveStatementV1(kind: Int): String?
    private external fun saveV1(
        db: ThreadSql, folder: Long, mode: Int, uid: String?, id: Long, part: Long,
        mid: String?, refs: String?, reply: String?, indexed: Boolean,
        files: LongConsumer, writer: LongBinaryOperator,
    ): Long

    fun removeByUid(db: SQLiteDatabase, folder: Long, uid: String, files: LongConsumer): Boolean {
        MailNativeLibrary.load()
        return pruneV1(adapter(db), folder, 0, 0L, 0L, uid, files)
    }

    fun removeLocal(
        db: SQLiteDatabase, folder: Long, id: Long, part: Long, uid: String?, deletedOnly: Boolean, files: LongConsumer,
    ): Boolean {
        MailNativeLibrary.load()
        return pruneV1(adapter(db), folder, if (deletedOnly) 2 else 1, id, part, uid, files)
    }

    fun detach(
        db: SQLiteDatabase, folder: Long, id: Long, part: Long, uid: String?, deleted: Boolean, files: LongConsumer,
    ): Boolean {
        MailNativeLibrary.load()
        check(db.inTransaction())
        return pruneV1(adapter(db), folder, if (deleted) 3 else 4, id, part, uid, files)
    }

    fun resetFolder(db: SQLiteDatabase, folder: Long, server: String?, files: LongConsumer): Boolean {
        MailNativeLibrary.load()
        check(db.inTransaction())
        return pruneV1(adapter(db), folder, 5, 0L, 0L, server, files)
    }

    fun removeRemoteFolder(db: SQLiteDatabase, server: String, files: LongConsumer) {
        MailNativeLibrary.load()
        check(db.inTransaction())
        pruneV1(adapter(db), 0L, 6, 0L, 0L, server, files)
    }

    private external fun pruneV1(
        db: ThreadSql, folder: Long, mode: Int, message: Long, part: Long, uid: String?, files: LongConsumer,
    ): Boolean

    fun prepare(db: SQLiteDatabase, create: Boolean, pop3: Boolean = false): LongArray {
        check(if (create) db.inTransaction() else !pop3)
        MailNativeLibrary.load()
        return prepareV1(adapter(db), if (pop3) 2 else if (create) 1 else 0)
    }

    private external fun prepareV1(db: ThreadSql, mode: Int): LongArray

    /** 0 = reject the whole writer; 1 = applied; 2 = refresh after commit; 3 = stale promotion candidate. */
    fun notification(
        db: SQLiteDatabase, account: String, mode: Int, update: Boolean,
        folder: Long = 0L, uid: String? = null, slot: Int? = null, stamp: Long = 0L,
    ): Int {
        check(db.inTransaction())
        MailNativeLibrary.load()
        return notificationV1(adapter(db), account, mode, folder, uid, slot?.toLong() ?: Long.MIN_VALUE, stamp, update)
    }

    private external fun notificationV1(
        db: ThreadSql, account: String, mode: Int, folder: Long, uid: String?, slot: Long, stamp: Long, update: Boolean,
    ): Int

    // No connection acquisition, coroutine dispatch or transaction here. Native
    // execution passes only fixed SQL, never interpolated mail or account values.
    private fun adapter(db: SQLiteDatabase) = BiFunction<String, Array<String>, LongArray> { sql, args ->
        when (sql.first()) {
            'S', 'W' -> db.rawQuery(sql, args).use { rows ->
                val width = rows.columnCount
                val result = LongArray(Math.multiplyExact(width, rows.count))
                var i = 0
                while (rows.moveToNext()) {
                    for (column in 0 until width) result[i++] = if (rows.isNull(column)) 0L else rows.getLong(column)
                }
                check(i == result.size) { "Incomplete thread query" }
                result
            }
            'I', 'U', 'D' -> db.compileStatement(sql).use { statement ->
                for (i in args.indices) statement.bindString(i + 1, args[i])
                longArrayOf(if (sql.first() == 'I') statement.executeInsert() else statement.executeUpdateDelete().toLong())
            }
            else -> error("Unknown thread operation")
        }
    }

    private external fun reconcileV1(db: ThreadSql, folder: Long, id: String?, refs: String?, reply: String?): LongArray
}
