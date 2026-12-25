package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.message.MessageHeaderParser
import app.smallthings.email.legacy.mailstore.LockableDatabase
import java.util.UUID
import kotlin.math.abs

/** Android bindings and file effects for the portable local transfer. */
internal class LocalMessageTransfers(
    private val lock: LockableDatabase,
    private val files: AttachmentFileManager,
    private val account: AccountId,
    private val prefix: LocalMessageUidPrefixProvider,
) {
    fun copyMessage(messageId: Long, destinationFolderId: Long): Long =
        transfer(messageId, destinationFolderId, copy = true)

    fun moveMessage(messageId: Long, destinationFolderId: Long): Long {
        Log.d("MoveMessageOperations", "Moving message [ID: $messageId] to folder [ID: $destinationFolderId]")
        return transfer(messageId, destinationFolderId, copy = false)
    }

    private fun transfer(source: Long, folder: Long, copy: Boolean): Long = lock.execute(true) { db ->
        val copiedRoot = if (copy) copyParts(db, source) else null
        val headers = db.rawQuery(LocalQuery.transferHeaders, arrayOf(source.toString())).use { cursor ->
            if (!cursor.moveToFirst()) error("Message not found: $source")
            val messageId = cursor.getString(0)
            val thread = cursor.getBlob(1)?.let(MessageHeaderParser::lastThreadFields)
            ThreadHeaders(messageId, thread?.get(0), thread?.get(1))
        }
        ThreadHeaderBackend.transfer(db, folder, copy, headers.messageIdHeader,
            headers.referencesHeader, headers.inReplyToHeader) { operation, row ->
            when (operation) {
                18L, 19L, 20L, 21L -> db.compileStatement(LocalQuery.transferSql(operation.toInt())).use { statement ->
                    statement.bindLong(1, folder)
                    statement.bindString(2, prefix.get() + UUID.randomUUID().toString())
                    statement.bindString(3, account.toString())
                    if (copiedRoot == null) statement.bindNull(4) else statement.bindLong(4, copiedRoot)
                    statement.bindLong(5, source)
                    if (row == 0L) {
                        statement.executeInsert().also { check(it > 0) { "Source message no longer exists" } }
                    } else {
                        statement.bindLong(6, row)
                        check(statement.executeUpdateDelete() == 1) { "Thread placeholder changed" }
                        row
                    }
                }
                24L, 25L -> {
                    if (operation == 24L) {
                        db.compileStatement(LocalQuery.transferSql(22)).use { statement ->
                            statement.bindLong(1, source)
                            check(statement.executeUpdateDelete() == 1) { "Source message changed" }
                        }
                    }
                    db.execSQL(LocalQuery.transferSql(operation.toInt()), arrayOf<Any>(row, source))
                    1L
                }
                else -> error("Invalid transfer effect")
            }
        }
    }

    // Never materialize data, headers or preambles in a CursorWindow to duplicate a part.
    private fun copyParts(db: SQLiteDatabase, messageId: Long): Long {
        val first = lock.nextMessagePartId(db)
        val parts = db.rawQuery(LocalQuery.partStructure, arrayOf(messageId.toString())).use { cursor ->
            check(cursor.moveToFirst()) { "Missing message parts" }
            val sourceRoot = cursor.getLong(3)
            val rows = LongArray(Math.multiplyExact(cursor.count, 3))
            var i = 0
            do {
                rows[i++] = cursor.getLong(0)
                rows[i++] = cursor.getLong(1)
                rows[i++] = cursor.getLong(2)
            } while (cursor.moveToNext())
            check(i == rows.size && LocalQuery.planCopyParts(sourceRoot, first, rows)) { "Invalid message part tree" }
            rows
        }
        db.compileStatement(LocalQuery.copyPart).use { statement ->
            statement.bindLong(2, first)
            statement.bindLong(5, parts[0])
            for (i in parts.indices step 3) {
                val fileInstruction = parts[i + 2]
                val destination = abs(fileInstruction)
                statement.bindLong(1, destination)
                statement.bindLong(3, parts[i + 1])
                statement.bindLong(4, parts[i])
                check(statement.executeInsert() == destination) { "Message part changed" }
                if (fileInstruction > 0) {
                    lock.onCopiedPartRollback(destination) { files.deleteFile(destination) }
                    files.copyFile(parts[i], destination)
                }
            }
        }
        return first
    }
}
