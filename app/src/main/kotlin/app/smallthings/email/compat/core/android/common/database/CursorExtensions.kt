package app.smallthings.email.compat.core.android.common.database

import android.database.AbstractCursor
import android.database.Cursor

fun <T> Cursor.map(block: (Cursor) -> T): List<T> {
    return List(count) { index ->
        moveToPosition(index)
        block(this)
    }
}

fun Cursor.getStringOrNull(columnName: String): String? {
    val columnIndex = getColumnIndex(columnName)
    return if (columnIndex == -1 || isNull(columnIndex)) null else getString(columnIndex)
}

fun Cursor.getIntOrNull(columnName: String): Int? {
    val columnIndex = getColumnIndex(columnName)
    return if (columnIndex == -1 || isNull(columnIndex)) null else getInt(columnIndex)
}

fun Cursor.getLongOrNull(columnName: String): Long? {
    val columnIndex = getColumnIndex(columnName)
    return if (columnIndex == -1 || isNull(columnIndex)) null else getLong(columnIndex)
}

fun Cursor.getStringOrThrow(columnName: String): String {
    return getStringOrNull(columnName) ?: error("Column $columnName must not be null")
}

fun Cursor.getIntOrThrow(columnName: String): Int {
    return getIntOrNull(columnName) ?: error("Column $columnName must not be null")
}

fun Cursor.getLongOrThrow(columnName: String): Long {
    return getLongOrNull(columnName) ?: error("Column $columnName must not be null")
}

/**
 * A dummy class that provides an empty cursor
 */
class EmptyCursor : AbstractCursor() {
    override fun getCount() = 0

    override fun getColumnNames() = arrayOf<String>()

    override fun getString(column: Int) = null

    override fun getShort(column: Int): Short = 0

    override fun getInt(column: Int) = 0

    override fun getLong(column: Int): Long = 0

    override fun getFloat(column: Int) = 0f

    override fun getDouble(column: Int) = 0.0

    override fun isNull(column: Int) = true
}
