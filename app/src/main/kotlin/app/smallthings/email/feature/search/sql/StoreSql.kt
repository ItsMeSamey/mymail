package app.smallthings.email.feature.search.sql

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement

/** Cached native plans. Values never become part of a statement. */
internal enum class StoreSql {
    ALL, FIRST, NEXT, SUCCESSORS, ONE, ENQUEUE, REPLACE, BIND_REVIEW, DISCARD, REMOVE, CLEAR,
    MARK, READ_EMPTY_REVIEW, MARK_EMPTY_REVIEW, FORGET_EMPTY_REVIEW, CLEAR_EMPTY_REVIEWS,
    TARGETS, UNREAD, CHANGE_UID, SUPERSEDE, LOCAL_ROWS, DELETED_ROWS, OPTIMIZE, FLAGS,
    REPAIR_GMAIL_LABEL, NEXT_PART_ID, PART_ID_IN_USE;

    val sql by lazy { LocalQuery.statement(49, name) }

    fun insert(db: SQLiteDatabase, vararg args: Any?): Long = bound(db, args) { it.executeInsert() }
    fun change(db: SQLiteDatabase, vararg args: Any?): Int = bound(db, args) { it.executeUpdateDelete() }

    private inline fun <T> bound(db: SQLiteDatabase, args: Array<out Any?>, perform: (SQLiteStatement) -> T): T =
        db.compileStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> DatabaseUtils.bindObjectToProgram(statement, index + 1, value) }
            perform(statement)
        }
}
