package app.smallthings.email.legacy.mailstore

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.legacy.storage.RobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Private in-memory database only; no account, transport, or send surface. */
class ComposeActionStoreTest : RobolectricTest() {
    @Test
    fun sameSourceReceiptWinsButPendingAndCompletedConflictsDoNotInsert() = withStore { db, store ->
        val draft = Long.MIN_VALUE + 3
        val part = Long.MAX_VALUE - 9
        seedDraft(db, draft, part, 10L)
        store.recordDraft(draft, "initial")
        val record = store.prepare("one", "first", draft, "initial", 10L)
        assertTrue(record.prepared)
        assertEquals(record, store.prepare("one", "first", draft, null, null))
        expectFailure<IllegalStateException>("Check failed.") {
            store.prepare("one", "other", draft, "initial", 10L)
        }
        expectFailure<ComposeSourceBusy>("Another send attempt owns this draft or composer") {
            store.prepare("other", "other", draft, "initial", 10L)
        }
        assertNull(store.find("other"))
        store.acknowledge("one", Long.MAX_VALUE)
        assertEquals(10L to "fixture", store.unchangedDraft("one"))
        store.recordDraft(draft, "edited")
        assertNull(store.unchangedDraft("one"))
        assertTrue(store.finish("one"))
        assertEquals("one", store.acknowledged(draft, "other")?.id)
        expectFailure<ComposeSourceBusy>("Another send attempt owns this draft or composer") {
            store.prepare("other", "other", draft, "edited", 10L)
        }
        assertTrue(store.release("one"))
        assertNull(store.acknowledged(draft, "other"))
        assertEquals("other", store.prepare("other", "other", draft, "edited", 10L).id)
    }

    @Test
    fun proofFailureAndOuterRollbackCannotCreateAReservation() = withStore { db, store ->
        seedDraft(db, 0L, 0L, 0L)
        expectFailure<IllegalStateException>("Draft revision is unavailable") {
            store.prepare("bad-folder", "draft owner", 0L, "fixture", 1L)
        }
        assertNull(store.find("bad-folder"))
        db.beginTransaction()
        try {
            assertEquals(0L, checkNotNull(store.prepare("rolled-back", "draft owner", 0L, "fixture", 0L).draftId))
        } finally {
            db.endTransaction()
        }
        assertNull(store.find("rolled-back"))
        assertNull(store.prepare("blank", "draft owner", null, null, null).draftId)
        assertFalse(store.retire("blank", "wrong editor"))
        assertTrue(store.retire("blank", "draft owner"))
    }

    @Test
    fun unrelatedOrphanReentryStillChecksLiveOwnershipLazily() {
        var reads = 0
        val row = ComposeAction("orphan", "old editor", null, "prepared")
        assertTrue(row.reentry(null, "old editor", null) { reads++; true })
        assertEquals(0, reads)
        assertFalse(row.reentry(null, "new editor", null) { reads++; true })
        assertEquals(1, reads)
        assertTrue(row.reentry(null, "new editor", null) { reads++; false })
        assertEquals(2, reads)
        assertFalse(row.copy(draftId = Long.MIN_VALUE).reentry(null, "new editor", null) { reads++; false })
        assertEquals(2, reads)
    }

    private inline fun <reified E : Exception> expectFailure(message: String, block: () -> Unit) {
        try {
            block()
            fail("Expected ${E::class.java.simpleName}")
        } catch (e: Exception) {
            assertEquals(E::class.java, e.javaClass)
            assertEquals(message, e.message)
        }
    }

    private fun seedDraft(db: SQLiteDatabase, draft: Long, part: Long, folder: Long) {
        db.execSQL("INSERT INTO messages VALUES (?, ?, ?, 'fixture', 0, 0)", arrayOf(draft, part, folder))
    }

    private fun withStore(test: (SQLiteDatabase, ComposeActionStore) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE compose_actions(action_id TEXT PRIMARY KEY, session_id TEXT NOT NULL, " +
                "draft_id INTEGER, draft_part INTEGER, draft_folder INTEGER, draft_revision TEXT, " +
                "state TEXT NOT NULL, queued_message_id INTEGER)")
            db.execSQL("CREATE TABLE compose_draft_revision(draft_id INTEGER PRIMARY KEY, root INTEGER NOT NULL, revision TEXT NOT NULL)")
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, message_part_id INTEGER, folder_id INTEGER, " +
                "uid TEXT, empty INTEGER, deleted INTEGER)")
            test(db, ComposeActionStore(db))
        }
    }
}
