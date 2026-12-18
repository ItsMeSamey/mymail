package app.smallthings.email.legacy.mailstore

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import app.smallthings.email.backend.MailNativeLibrary
import java.util.function.IntFunction

/** An account-local action tracks one explicitly approved send revision. No message content is stored here. */
class ComposeSourceBusy : IllegalStateException("Another send attempt owns this draft or composer")

data class ComposeAction(val id: String, val session: String, val draftId: Long?, val state: String) {
    @Volatile private var bits = -1
    private fun phase(): Int {
        val cached = bits
        return if (cached >= 0) cached else ComposerJournalBackend.phaseV1(state).also { bits = it }
    }
    val queued: Boolean get() = phase() and 2 != 0
    internal val prepared: Boolean get() = phase() and 1 != 0
    internal val finished: Boolean get() = phase() and 4 != 0

    internal fun reentry(action: String?, editor: String, draft: Long?, live: () -> Boolean): Boolean {
        val index = (if (id == action) 1 else 0) or (if (session == editor) 2 else 0) or
            (if (draft != null && draftId == draft) 4 else 0) or (if (draftId == null) 8 else 0)
        return when (ComposerJournalBackend.reentryTable ushr (index * 2) and 3) {
            1 -> true
            2 -> !live()
            else -> false
        }
    }
}

/** Statements and protocol decisions are native; Android owns SQLite and the transaction. */
private object ComposerJournalBackend {
    init { MailNativeLibrary.load() }
    external fun statementV1(op: Int): String
    external fun phaseV1(state: String): Int
    val reentryTable by lazy { reentryTableV1() }
    private external fun reentryTableV1(): Int
    external fun prepareV1(hasDraft: Boolean, callback: IntFunction<Any?>): ComposeAction
}

private enum class JournalSql {
    FIND, DONE_BY_DRAFT, DONE_BY_SESSION, DONE_BY_EITHER, UNRESOLVED, DRAFT_PROOF,
    INSERT_BLANK, INSERT_DRAFT, RETIRE, RELEASE, ACKNOWLEDGE, UNCHANGED, FINISH, RECORD_DRAFT;

    val text by lazy { ComposerJournalBackend.statementV1(ordinal) }

    fun <T> bind(db: SQLiteDatabase, vararg args: Any?, use: (SQLiteStatement) -> T): T =
        db.compileStatement(text).use { stmt ->
            args.forEachIndexed { i, arg -> DatabaseUtils.bindObjectToProgram(stmt, i + 1, arg) }
            use(stmt)
        }

    fun change(db: SQLiteDatabase, vararg args: Any?): Boolean =
        bind(db, *args) { it.executeUpdateDelete() == 1 }
}

internal class ComposeActionStore(private val db: SQLiteDatabase) {
    fun find(id: String): ComposeAction? = query(JournalSql.FIND, id).firstOrNull()

    fun acknowledged(draftId: Long?, session: String?): ComposeAction? = when {
        draftId != null && session != null -> query(JournalSql.DONE_BY_EITHER, draftId.toString(), session).lastOrNull()
        draftId != null -> query(JournalSql.DONE_BY_DRAFT, draftId.toString()).lastOrNull()
        session != null -> query(JournalSql.DONE_BY_SESSION, session).lastOrNull()
        else -> null
    }

    fun unresolved(): List<ComposeAction> = query(JournalSql.UNRESOLVED)

    /** Called under the account writer lock. The native call is synchronous on this thread. */
    fun prepare(id: String, session: String, draftId: Long?, revision: String?, folder: Long?): ComposeAction {
        var prior: ComposeAction? = null
        var part = 0L
        var checkedFolder = 0L
        return ComposerJournalBackend.prepareV1(draftId != null, IntFunction<Any?> { step ->
            when (step) {
                0 -> find(id).also { prior = it }
                1 -> prior?.let { it.session == session && it.draftId == draftId } == true
                2 -> unresolved().any { it.session == session || (draftId != null && it.draftId == draftId) }
                3 -> acknowledged(draftId, session) != null
                4 -> db.rawQuery(JournalSql.DRAFT_PROOF.text, arrayOf(checkNotNull(draftId).toString())).use {
                    // Fail inside the cursor scope so a close failure is suppressed as before.
                    check(it.moveToFirst() && !it.isNull(0) && it.getLong(1) == folder) {
                        "Draft revision is unavailable"
                    }
                    part = it.getLong(0)
                    checkedFolder = it.getLong(1)
                    true
                }
                5 -> {
                    if (draftId == null) {
                        JournalSql.INSERT_BLANK.bind(db, id, session) { it.executeInsert() }
                    } else {
                        JournalSql.INSERT_DRAFT.bind(db, id, session, draftId, part, checkedFolder, revision) { it.executeInsert() }
                    }
                    ComposeAction(id, session, draftId, "prepared")
                }
                6 -> throw ComposeSourceBusy()
                else -> error("Invalid composer journal operation")
            }
        })
    }

    fun retire(id: String, session: String): Boolean =
        find(id)?.session == session && JournalSql.RETIRE.change(db, id)

    fun release(id: String): Boolean = JournalSql.RELEASE.change(db, id)

    fun acknowledge(id: String, messageId: Long) {
        check(JournalSql.ACKNOWLEDGE.change(db, messageId, id))
    }

    /** Recheck in the same transaction as any source mutation. */
    fun unchangedDraft(id: String): Pair<Long, String>? =
        db.rawQuery(JournalSql.UNCHANGED.text, arrayOf(id)).use {
            if (it.moveToFirst() && !it.isNull(1)) it.getLong(0) to it.getString(1) else null
        }

    fun finish(id: String): Boolean = JournalSql.FINISH.change(db, id)

    fun recordDraft(id: Long, revision: String) {
        db.execSQL(JournalSql.RECORD_DRAFT.text, arrayOf<Any>(revision, id))
    }

    private fun query(sql: JournalSql, vararg args: String): List<ComposeAction> = db.rawQuery(sql.text, args).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(ComposeAction(cursor.getString(0), cursor.getString(1),
                if (cursor.isNull(2)) null else cursor.getLong(2), cursor.getString(3)))
        }
    }
}
