package app.smallthings.email.legacy.mailstore

import android.content.ContentValues
import app.smallthings.email.compat.core.android.common.database.getIntOrThrow
import app.smallthings.email.compat.core.android.common.database.getLongOrThrow
import app.smallthings.email.compat.core.android.common.database.getStringOrNull
import app.smallthings.email.compat.core.android.common.database.getStringOrThrow
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
class OutboxStateRepository(
    private val database: LockableDatabase,
    private val clock: Clock,
) {

    fun getOutboxState(messageId: Long): OutboxState {
        return database.execute(false) { db ->
            db.query(
                TABLE_NAME,
                COLUMNS,
                "$COLUMN_MESSAGE_ID = ?",
                arrayOf(messageId.toString()),
                null,
                null,
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw IllegalStateException("No outbox_state entry for message with id $messageId")
                }

                val sendStateString = cursor.getStringOrThrow(COLUMN_SEND_STATE)
                val numberOfSendAttempts = cursor.getIntOrThrow(COLUMN_NUMBER_OF_SEND_ATTEMPTS)
                val sendErrorTimestamp = cursor.getLongOrThrow(COLUMN_ERROR_TIMESTAMP)
                val sendError = cursor.getStringOrNull(COLUMN_ERROR)

                val sendState = SendState.fromDatabaseName(sendStateString)

                OutboxState(sendState, numberOfSendAttempts, sendError, sendErrorTimestamp)
            }
        }
    }

    fun getSubmission(messageId: Long): OutboxSubmission? {
        return database.execute(false) { db ->
            db.rawQuery(
                "SELECT attempt_id, disposition, discard_requested FROM outbox_submission WHERE message_id = ?",
                arrayOf(messageId.toString()),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                OutboxSubmission(
                    attemptId = cursor.getString(0),
                    disposition = OutboxSubmission.Disposition.fromDatabaseName(cursor.getString(1)),
                    discardRequested = cursor.getInt(2) != 0,
                )
            }
        }
    }

    /** Claims the same live row that the caller loaded. Only the winner can submit it. */
    fun claimSubmission(messageId: Long, folderId: Long, uid: String): OutboxSubmission? {
        return database.execute(true) { db ->
            val claimed = db.compileStatement(
                """
                UPDATE outbox_state
                SET send_state = ?, number_of_send_attempts = number_of_send_attempts + 1,
                    error_timestamp = ?, error = ?
                WHERE message_id = ? AND send_state = ?
                    AND EXISTS (
                        SELECT 1 FROM messages WHERE id = ? AND folder_id = ? AND uid = ? AND deleted = 0 AND empty = 0
                    )
                """.trimIndent(),
            ).use { statement ->
                statement.bindString(1, SendState.ERROR.databaseName)
                statement.bindLong(2, clock.now().toEpochMilliseconds())
                statement.bindString(3, "Delivery could not be confirmed")
                statement.bindLong(4, messageId)
                statement.bindString(5, SendState.READY.databaseName)
                statement.bindLong(6, messageId)
                statement.bindLong(7, folderId)
                statement.bindString(8, uid)
                statement.executeUpdateDelete() == 1
            }
            if (!claimed) return@execute null

            val attemptId = UUID.randomUUID().toString()
            val values = ContentValues().apply {
                put("message_id", messageId)
                put("attempt_id", attemptId)
                put("disposition", OutboxSubmission.Disposition.SUBMITTING.databaseName)
            }
            db.insertOrThrow("outbox_submission", null, values)
            OutboxSubmission(attemptId, OutboxSubmission.Disposition.SUBMITTING, discardRequested = false)
        }
    }

    fun getOutboxRows(folderId: Long): List<Pair<Long, String>> =
        database.execute(false) { db ->
            db.rawQuery(
                "SELECT id, uid FROM messages WHERE folder_id = ? AND empty = 0 ORDER BY date DESC",
                arrayOf(folderId.toString()),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
                }
            }
        }

    /** Only a READY row with no transport receipt changes state. Attempts and errors stay intact. */
    fun pauseForDelete(messageId: Long, folderId: Long, uid: String): Boolean =
        changeDeletePause(messageId, folderId, uid, SendState.READY, SendState.PAUSED_FOR_DELETE)

    fun undoDeletePause(messageId: Long, folderId: Long, uid: String): Boolean =
        changeDeletePause(messageId, folderId, uid, SendState.PAUSED_FOR_DELETE, SendState.READY)

    private fun changeDeletePause(messageId: Long, folderId: Long, uid: String, before: SendState, after: SendState): Boolean =
        database.execute(true) { db ->
            db.compileStatement(
                """
                UPDATE outbox_state SET send_state = ? WHERE message_id = ? AND send_state = ?
                    AND EXISTS (SELECT 1 FROM messages m WHERE m.id = outbox_state.message_id
                        AND m.folder_id = ? AND m.uid = ? AND m.deleted = 0 AND m.empty = 0)
                    AND NOT EXISTS (SELECT 1 FROM outbox_submission s WHERE s.message_id = outbox_state.message_id)
                """,
            ).use { statement ->
                statement.bindString(1, after.databaseName)
                statement.bindLong(2, messageId)
                statement.bindString(3, before.databaseName)
                statement.bindLong(4, folderId)
                statement.bindString(5, uid)
                statement.executeUpdateDelete() == 1
            }
        }

    fun isPausedForDelete(messageId: Long): Boolean = database.execute(false) { db ->
        db.rawQuery(
            "SELECT 1 FROM outbox_state WHERE message_id = ? AND send_state = ?",
            arrayOf(messageId.toString(), SendState.PAUSED_FOR_DELETE.databaseName),
        ).use { it.moveToFirst() }
    }

    fun isCurrentMessage(messageId: Long, folderId: Long, uid: String): Boolean =
        database.execute(false) { db ->
            db.rawQuery(
                "SELECT 1 FROM messages WHERE id = ? AND folder_id = ? AND uid = ? AND deleted = 0 AND empty = 0",
                arrayOf(messageId.toString(), folderId.toString(), uid),
            ).use { it.moveToFirst() }
        }

    fun removeAcceptedSubmission(messageId: Long, attemptId: String) {
        database.execute(true) { db ->
            db.delete(
                TABLE_NAME,
                "$COLUMN_MESSAGE_ID = ? AND EXISTS (" +
                    "SELECT 1 FROM outbox_submission WHERE message_id = ? AND attempt_id = ? " +
                    "AND disposition = 'accepted')",
                arrayOf(messageId.toString(), messageId.toString(), attemptId),
            )
        }
    }

    fun markAccepted(messageId: Long, attemptId: String) {
        database.execute(true) { db ->
            val values = ContentValues().apply {
                put("disposition", OutboxSubmission.Disposition.ACCEPTED.databaseName)
            }
            check(db.update(
                "outbox_submission",
                values,
                "message_id = ? AND attempt_id = ? AND disposition = 'submitting'",
                arrayOf(messageId.toString(), attemptId),
            ) == 1) { "Outbox submission ownership changed" }
            val legacyError = ContentValues().apply { put(COLUMN_ERROR, "Message sent. Sent copy is pending.") }
            check(db.update(TABLE_NAME, legacyError, "$COLUMN_MESSAGE_ID = ?", arrayOf(messageId.toString())) == 1)
        }
    }

    fun markDiscardRequested(messageId: Long, attemptId: String) {
        database.execute(true) { db ->
            val values = ContentValues().apply { put("discard_requested", 1) }
            check(db.update(
                "outbox_submission",
                values,
                "message_id = ? AND attempt_id = ? AND disposition = 'accepted'",
                arrayOf(messageId.toString(), attemptId),
            ) == 1) { "Outbox submission ownership changed" }
        }
    }

    fun finishRejectedSubmission(
        messageId: Long,
        attemptId: String,
        permanentFailure: Boolean,
        error: String?,
        refundAttempt: Boolean,
        attemptLimit: Int,
    ) {
        database.execute(true) { db ->
            val sendState = when {
                refundAttempt -> SendState.READY
                permanentFailure -> SendState.ERROR
                getOutboxState(messageId).numberOfSendAttempts >= attemptLimit -> SendState.RETRIES_EXCEEDED
                else -> SendState.READY
            }
            check(db.delete(
                "outbox_submission",
                "message_id = ? AND attempt_id = ? AND disposition = 'submitting'",
                arrayOf(messageId.toString(), attemptId),
            ) == 1) { "Outbox submission ownership changed" }
            val values = ContentValues().apply {
                put(COLUMN_SEND_STATE, sendState.databaseName)
                put(COLUMN_ERROR, error.takeIf { sendState == SendState.ERROR })
                put(COLUMN_ERROR_TIMESTAMP, if (sendState == SendState.READY) 0L else clock.now().toEpochMilliseconds())
            }
            check(db.update(TABLE_NAME, values, "$COLUMN_MESSAGE_ID = ?", arrayOf(messageId.toString())) == 1)
            if (refundAttempt) decrementSendAttempts(messageId)
        }
    }

    fun initializeOutboxState(messageId: Long) {
        database.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put(COLUMN_MESSAGE_ID, messageId)
                put(COLUMN_SEND_STATE, SendState.READY.databaseName)
            }

            db.insertOrThrow(TABLE_NAME, null, contentValues)
        }
    }

    fun removeOutboxState(messageId: Long) {
        database.execute(false) { db ->
            db.delete(TABLE_NAME, "$COLUMN_MESSAGE_ID = ?", arrayOf(messageId.toString()))
        }
    }

    fun incrementSendAttempts(messageId: Long) {
        database.execute(false) { db ->
            db.execSQL(
                "UPDATE $TABLE_NAME " +
                    "SET $COLUMN_NUMBER_OF_SEND_ATTEMPTS = $COLUMN_NUMBER_OF_SEND_ATTEMPTS + 1 " +
                    "WHERE $COLUMN_MESSAGE_ID = ?",
                arrayOf(messageId.toString()),
            )
        }
    }

    fun decrementSendAttempts(messageId: Long) {
        database.execute(false) { db ->
            db.execSQL(
                "UPDATE $TABLE_NAME " +
                    "SET $COLUMN_NUMBER_OF_SEND_ATTEMPTS = $COLUMN_NUMBER_OF_SEND_ATTEMPTS - 1 " +
                    "WHERE $COLUMN_MESSAGE_ID = ?",
                arrayOf(messageId.toString()),
            )
        }
    }

    fun setSendAttemptError(messageId: Long, errorMessage: String) {
        @OptIn(ExperimentalTime::class)
        val sendErrorTimestamp = clock.now().toEpochMilliseconds()

        database.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put(COLUMN_SEND_STATE, SendState.ERROR.databaseName)
                put(COLUMN_ERROR_TIMESTAMP, sendErrorTimestamp)
                put(COLUMN_ERROR, errorMessage)
            }

            db.update(TABLE_NAME, contentValues, "$COLUMN_MESSAGE_ID = ?", arrayOf(messageId.toString()))
        }
    }

    fun setSendAttemptsExceeded(messageId: Long) {
        @OptIn(ExperimentalTime::class)
        val sendErrorTimestamp = clock.now().toEpochMilliseconds()

        database.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put(COLUMN_SEND_STATE, SendState.RETRIES_EXCEEDED.databaseName)
                put(COLUMN_ERROR_TIMESTAMP, sendErrorTimestamp)
                putNull(COLUMN_ERROR)
            }

            db.update(TABLE_NAME, contentValues, "$COLUMN_MESSAGE_ID = ?", arrayOf(messageId.toString()))
        }
    }

    companion object {
        private const val TABLE_NAME = "outbox_state"
        private const val COLUMN_MESSAGE_ID = "message_id"
        private const val COLUMN_SEND_STATE = "send_state"
        private const val COLUMN_NUMBER_OF_SEND_ATTEMPTS = "number_of_send_attempts"
        private const val COLUMN_ERROR_TIMESTAMP = "error_timestamp"
        private const val COLUMN_ERROR = "error"

        private val COLUMNS = arrayOf(
            COLUMN_SEND_STATE,
            COLUMN_NUMBER_OF_SEND_ATTEMPTS,
            COLUMN_ERROR_TIMESTAMP,
            COLUMN_ERROR,
        )
    }
}
