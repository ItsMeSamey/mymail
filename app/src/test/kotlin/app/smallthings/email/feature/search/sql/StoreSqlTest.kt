package app.smallthings.email.feature.search.sql

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.storage.RobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreSqlTest : RobolectricTest() {
    @Test
    fun attachmentIdAllocationReservesRollbackHighWaterAndSignalsOverflow() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE message_parts(id INTEGER PRIMARY KEY)")
            fun next(retained: Long): Long = db.compileStatement(StoreSql.NEXT_PART_ID.sql).use { stmt ->
                stmt.bindLong(1, retained)
                stmt.simpleQueryForLong()
            }
            assertEquals(1L, next(0))
            val wide = (1L shl 32) + 3
            db.execSQL("INSERT INTO message_parts(id) VALUES(?)", arrayOf(wide))
            assertEquals(wide + 1, next(0))
            assertEquals(wide + 8, next(wide + 7))
            assertEquals(0L, next(Long.MAX_VALUE))
            db.execSQL("INSERT INTO message_parts(id) VALUES(?)", arrayOf(Long.MAX_VALUE))
            assertEquals(0L, next(0))
            db.compileStatement(StoreSql.PART_ID_IN_USE.sql).use { stmt ->
                stmt.bindLong(1, wide)
                assertEquals(1L, stmt.simpleQueryForLong())
                stmt.bindLong(1, wide + 1)
                assertEquals(0L, stmt.simpleQueryForLong())
            }
        }
    }

    @Test
    fun gmailRepairUsesLegacyLiteralOrderAndNeverChangesProviderIdentity() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY, name TEXT, server_id TEXT)")
            val names = listOf("[Gmail]/Sent", "☃/[Google Mail]/[Gmail]/A", "[gMaIl]/Drafts", "Exact [?]", null)
            names.forEach { name ->
                db.compileStatement("INSERT INTO folders(name,server_id) VALUES(?,?)").use { row ->
                    if (name == null) row.bindNull(1) else row.bindString(1, name)
                    row.bindString(2, "[Gmail]/server")
                    row.executeInsert()
                }
            }
            db.execSQL(StoreSql.REPAIR_GMAIL_LABEL.sql)
            db.rawQuery("SELECT name,server_id FROM folders ORDER BY id", null).use { rows ->
                for (expected in listOf("Sent", "☃/A", "[gMaIl]/Drafts", "Exact [?]", null)) {
                    assertTrue(rows.moveToNext())
                    assertEquals(expected, rows.getString(0))
                    assertEquals("[Gmail]/server", rows.getString(1))
                }
            }
        }
    }

    @Test
    fun flagsHaveExactlyFourDedicatedWritesAndOrderedExtraTokens() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, read,flagged,answered,forwarded,deleted,flags)")
            db.execSQL("INSERT INTO messages(id,deleted) VALUES(1,1)")
            val columns = listOf(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED)
            val dedicated = columns + Flag.DELETED
            val masks = listOf(0, 0xffff, 0xaaaa, 0x5555) + Flag.entries.map { 1 shl it.ordinal }
            for (bits in masks) {
                val enabled = Flag.entries.filter { bits and (1 shl it.ordinal) != 0 }
                assertEquals(1, StoreSql.FLAGS.change(db, bits, 1L))
                db.rawQuery("SELECT read,flagged,answered,forwarded,deleted,flags FROM messages", null).use { row ->
                    assertTrue(row.moveToFirst())
                    columns.forEachIndexed { i, flag -> assertEquals(if (flag in enabled) 1 else 0, row.getInt(i)) }
                    assertEquals(1, row.getInt(4))
                    assertEquals(enabled.filterNot { it in dedicated }.joinToString(",") { it.name }, row.getString(5))
                }
            }
        }
    }

    @Test
    fun markersAndReceiptsRemainDistinctAndStaleBindingsDoNotDiscardNewerData() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE pending_commands(id INTEGER PRIMARY KEY, command TEXT, data TEXT)")
            db.execSQL("CREATE TABLE account_extra_values(name TEXT PRIMARY KEY, value_text TEXT)")
            val payload = "quoted'?,☃"
            val id = StoreSql.ENQUEUE.insert(db, "transfer", payload)
            val second = StoreSql.ENQUEUE.insert(db, "replace", "old")
            assertEquals(0, StoreSql.BIND_REVIEW.change(db, "bound", id, "transfer", "other"))
            assertEquals(1, StoreSql.BIND_REVIEW.change(db, "bound", id, "transfer", payload))
            assertEquals(0, StoreSql.DISCARD.change(db, id, "transfer", payload))
            assertEquals(1, StoreSql.DISCARD.change(db, id, "transfer", "bound"))
            assertEquals(0, StoreSql.REPLACE.change(db, "new", second, "other"))
            assertEquals(1, StoreSql.REPLACE.change(db, "new", second, "replace"))
            db.rawQuery(StoreSql.NEXT.sql, arrayOf(id.toString(), "2")).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(second, row.getLong(0))
                assertEquals("new", row.getString(2))
            }
            StoreSql.MARK_EMPTY_REVIEW.insert(db, 1L, "generation")
            StoreSql.MARK_EMPTY_REVIEW.insert(db, Long.MAX_VALUE, "wide")
            StoreSql.MARK.insert(db, "reviewedTransfer/1", "receipt")
            db.rawQuery(StoreSql.READ_EMPTY_REVIEW.sql, arrayOf(Long.MAX_VALUE.toString())).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("wide", row.getString(0))
            }
            assertEquals(1, StoreSql.FORGET_EMPTY_REVIEW.change(db, Long.MAX_VALUE))
            assertEquals(1, StoreSql.CLEAR_EMPTY_REVIEWS.change(db))
            db.rawQuery(FolderSql.ACCOUNT_TEXT.sql, arrayOf("reviewedTransfer/1")).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("receipt", row.getString(0))
            }
        }
    }
}
