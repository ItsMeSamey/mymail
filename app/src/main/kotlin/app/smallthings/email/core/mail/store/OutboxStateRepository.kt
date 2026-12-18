package app.smallthings.email.legacy.mailstore

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.legacy.LegacyMail
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
class OutboxStateRepository(
    private val database: LockableDatabase,
    private val clock: Clock,
) {
    private enum class Read {
        STATE, RECEIPT, ROWS, PAUSED, LIVE;

        val sql by lazy { checkNotNull(SmtpStatusBackend.journalReadV1(ordinal)) }
    }

    fun getOutboxState(messageId: Long): OutboxState = database.execute(false) { db ->
        db.rawQuery(Read.STATE.sql, arrayOf(messageId.toString())).use { row ->
            check(row.moveToFirst()) { "No outbox_state entry for message with id $messageId" }
            check(!row.isNull(0) && !row.isNull(1) && !row.isNull(2))
            OutboxState(SendState.fromDatabaseName(row.getString(0)), row.getInt(1), row.getString(3), row.getLong(2))
        }
    }

    fun getSubmission(messageId: Long): OutboxSubmission? = database.execute(false) { db ->
        db.rawQuery(Read.RECEIPT.sql, arrayOf(messageId.toString())).use { row ->
            if (!row.moveToFirst()) null else OutboxSubmission(
                row.getString(0), OutboxSubmission.Disposition.fromDatabaseName(row.getString(1)), row.getInt(2) != 0,
            )
        }
    }

    fun getOutboxRows(folderId: Long): List<Pair<Long, String>> = database.execute(false) { db ->
        db.rawQuery(Read.ROWS.sql, arrayOf(folderId.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0) to rows.getString(1)) }
        }
    }

    fun isPausedForDelete(messageId: Long): Boolean = database.execute(false) { db ->
        db.rawQuery(Read.PAUSED.sql, arrayOf(messageId.toString())).use { it.moveToFirst() }
    }

    fun isCurrentMessage(messageId: Long, folderId: Long, uid: String): Boolean = database.execute(false) { db ->
        db.rawQuery(Read.LIVE.sql, arrayOf(messageId.toString(), folderId.toString(), uid)).use { it.moveToFirst() }
    }

    // 0..7 are reserved for Receipt. These are local journal operations only.
    private enum class Mutation(val code: Int) {
        CLAIM(8), PAUSE(9), RESUME(10), DISCARD(11), CLEANUP(12), INITIALIZE(13),
    }

    fun claimSubmission(messageId: Long, folderId: Long, uid: String): OutboxSubmission? {
        val attempt = UUID.randomUUID().toString()
        if (!write(Mutation.CLAIM.code, messageId, folderId, uid, attempt)) return null
        return OutboxSubmission(attempt, OutboxSubmission.Disposition.SUBMITTING, discardRequested = false)
    }

    fun pauseForDelete(messageId: Long, folderId: Long, uid: String) = write(Mutation.PAUSE.code, messageId, folderId, uid)
    fun undoDeletePause(messageId: Long, folderId: Long, uid: String) = write(Mutation.RESUME.code, messageId, folderId, uid)

    fun markDiscardRequested(messageId: Long, attemptId: String) {
        write(Mutation.DISCARD.code, messageId, attempt = attemptId)
    }

    fun removeAcceptedSubmission(messageId: Long, attemptId: String) {
        write(Mutation.CLEANUP.code, messageId, attempt = attemptId)
    }

    fun initializeOutboxState(messageId: Long) {
        write(Mutation.INITIALIZE.code, messageId)
    }

    fun markAccepted(messageId: Long, attemptId: String) {
        write(Receipt.MarkAccepted.ordinal, messageId, attempt = attemptId)
    }

    internal fun finishRejectedSubmission(messageId: Long, attemptId: String, receipt: Receipt, reason: String?) {
        check(receipt in Receipt.RefundAuthentication..Receipt.ReadAttempts)
        write(receipt.ordinal, messageId, attempt = attemptId, reason = reason)
    }

    // Keep account-bound IDs, attempt tokens and nullable errors on the platform.
    // A failed statement escapes the owner and rolls back the complete journal transition.
    private fun write(
        op: Int, messageId: Long, folderId: Long? = null, uid: String? = null,
        attempt: String? = null, reason: String? = null,
    ): Boolean = database.execute(true) { db ->
        check(messageId > 0 && db.inTransaction())
        SmtpStatusBackend.journalWriteV1(op, LegacyMail.MAX_SEND_ATTEMPTS) { sql, bindings ->
            db.compileStatement(sql).use { statement ->
                bindings.forEachIndexed { i, key ->
                    val n = i + 1
                    when (key) {
                        'm' -> statement.bindLong(n, messageId)
                        'f' -> statement.bindLong(n, checkNotNull(folderId))
                        'u' -> statement.bindString(n, checkNotNull(uid))
                        'a' -> statement.bindString(n, checkNotNull(attempt))
                        't' -> statement.bindLong(n, clock.now().toEpochMilliseconds())
                        'e' -> if (reason == null) statement.bindNull(n) else statement.bindString(n, reason)
                        else -> error("Unknown journal binding")
                    }
                }
                when (sql.first()) {
                    'S' -> statement.simpleQueryForLong()
                    'I' -> if (statement.executeInsert() == messageId) 1L else 0L
                    'U', 'D' -> statement.executeUpdateDelete().toLong()
                    else -> error("Invalid journal operation")
                }
            }
        }
    }
}
