package app.smallthings.email.legacy.mailstore

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** An account-local action tracks one explicitly approved send revision. No message content is stored here. */
class ComposeSourceBusy : IllegalStateException("Another send attempt owns this draft or composer")

data class ComposeAction(val id: String, val session: String, val draftId: Long?, val state: String) {
    val queued: Boolean get() = state == "queued" || state == "done" || state == "released"
}

internal class ComposeActionStore(private val db: SQLiteDatabase) {
    fun find(id: String): ComposeAction? = query("action_id = ?", arrayOf(id)).firstOrNull()

    fun acknowledged(draftId: Long?, session: String?): ComposeAction? {
        val args = listOfNotNull(draftId?.toString(), session).toTypedArray()
        if (args.isEmpty()) return null
        val keys = listOfNotNull(draftId?.let { "draft_id = ?" }, session?.let { "session_id = ?" })
        return query("state = 'done' AND (" + keys.joinToString(" OR ") + ")", args).lastOrNull()
    }

    fun unresolved(): List<ComposeAction> = query("state IN ('prepared','queued')", emptyArray())

    /** Called under the account writer lock. Another editor may already own this source. */
    fun prepare(id: String, session: String, draftId: Long?, draftRevision: String?, draftFolder: Long?): ComposeAction {
        find(id)?.let {
            check(it.session == session && it.draftId == draftId)
            return it
        }
        unresolved().firstOrNull { it.session == session || (draftId != null && it.draftId == draftId) }?.let { throw ComposeSourceBusy() }
        if (acknowledged(draftId, session) != null) throw ComposeSourceBusy()
        val values = ContentValues().apply {
            put("action_id", id)
            put("session_id", session)
            put("draft_id", draftId)
            put("state", "prepared")
        }
        if (draftId != null) {
            db.rawQuery("SELECT message_part_id, folder_id FROM messages WHERE id = ? AND empty = 0 AND deleted = 0",
                arrayOf(draftId.toString())).use { cursor ->
                check(cursor.moveToFirst() && !cursor.isNull(0) && cursor.getLong(1) == draftFolder) { "Draft revision is unavailable" }
                values.put("draft_part", cursor.getLong(0))
                values.put("draft_folder", cursor.getLong(1))
                values.put("draft_revision", draftRevision)
            }
        }
        db.insertOrThrow("compose_actions", null, values)
        return ComposeAction(id, session, draftId, "prepared")
    }

    fun retire(id: String, session: String): Boolean =
        find(id)?.session == session && transition(id, "prepared", "retired")

    fun release(id: String): Boolean = transition(id, "done", "released")

    fun acknowledge(id: String, messageId: Long) {
        val values = ContentValues().apply {
            put("state", "queued")
            put("queued_message_id", messageId)
        }
        check(db.update("compose_actions", values, "action_id = ? AND state = 'prepared'", arrayOf(id)) == 1)
    }

    /** Recheck in the same transaction as any source mutation. */
    fun unchangedDraft(id: String): Pair<Long, String>? = db.rawQuery(
        "SELECT m.folder_id, m.uid FROM compose_actions a JOIN messages m ON m.id = a.draft_id " +
            "AND m.message_part_id = a.draft_part AND m.folder_id = a.draft_folder " +
            "JOIN compose_draft_revision g ON g.draft_id = a.draft_id AND g.revision = a.draft_revision " +
            "WHERE a.action_id = ? AND a.state = 'queued' AND m.empty = 0 AND m.deleted = 0",
        arrayOf(id),
    ).use { if (it.moveToFirst() && !it.isNull(1)) it.getLong(0) to it.getString(1) else null }

    fun finish(id: String): Boolean = transition(id, "queued", "done")

    private fun transition(id: String, old: String, new: String): Boolean {
        val values = ContentValues().apply { put("state", new) }
        return db.update("compose_actions", values, "action_id = ? AND state = ?", arrayOf(id, old)) == 1
    }

    private fun query(where: String, args: Array<String>): List<ComposeAction> = db.rawQuery(
        "SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE $where ORDER BY rowid", args,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(ComposeAction(cursor.getString(0), cursor.getString(1),
                if (cursor.isNull(2)) null else cursor.getLong(2), cursor.getString(3)))
        }
    }
}
