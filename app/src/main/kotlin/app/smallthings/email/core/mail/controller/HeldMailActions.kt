package app.smallthings.email.legacy.controller

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingFolderMutation
import app.smallthings.email.legacy.mailstore.LocalStore
import java.security.MessageDigest
import java.util.UUID

internal data class HeldMailAction(
    val key: Key, val operation: Operation, val disposition: Disposition,
    val source: String?, val destination: String?, val firstUid: String?, val count: Int,
) {
    data class Key(val account: String, val folder: Long, val id: Long, val revision: String)
    enum class Operation { DELETE, MOVE, COPY, READ, UNREAD, FLAG, EXPUNGE, MARK_FOLDER_READ, EMPTY_SPAM, EMPTY_TRASH }
    enum class Disposition { UNCONFIRMED, TRANSFER_UNCERTAIN, TRANSFER_ACKNOWLEDGED, PARTIAL_RECEIPT, UNREADABLE_MAILBOX, ORIGINAL_FOLDER_UNAVAILABLE }
}

internal enum class HeldDiscardResult { REMOVED, ALREADY_ABSENT, CHANGED }

internal class HeldMailActions(
    private val store: LocalStore,
    private val reviewer: String?,
    private val currentAccount: () -> LegacyAccount?,
) {
    private val serializer = PendingCommandSerializer.getInstance()

    fun list(account: AccountId, folderId: Long): List<HeldMailAction> = store.database.execute(true) { db ->
        if (!store.getFolder(folderId).exists()) return@execute emptyList()
        store.pendingCommands.mapNotNull { describe(db, account, folderId, it) }
    }

    data class Page(val actions: List<HeldMailAction>, val nextAfterId: Long?)

    fun page(account: AccountId, folderId: Long, afterId: Long, limit: Int): Page? = store.database.execute(true) { db ->
        require(limit in 1..25)
        if (!store.getFolder(folderId).exists()) return@execute null
        val commands = store.getPendingCommandsAfter(afterId, limit + 1)
        val scanned = commands.take(limit)
        val next = if (commands.size > limit) scanned.last().databaseId else null
        Page(scanned.mapNotNull { describe(db, account, folderId, it) }, next)
    }

    private fun describe(db: SQLiteDatabase, account: AccountId, folderId: Long, entry: MessagingControllerCommands.PendingCommand): HeldMailAction? {
        val empty = unreadableEmpty(entry)
        if (empty != null) {
            return describeEmpty(db, account.toString(), folderId, entry, empty, createKey = true)
        }
        val command = entry as? PendingFolderMutation ?: return null
        if (!command.needsReview || !command.affects(folderId)) return null
        // The pending table reuses numeric row IDs. Bind older held records before exposing a confirmation.
        if (command.reviewId == null) {
            command.reviewId = UUID.randomUUID().toString()
            store.replacePendingCommand(command, command)
        }
        val uids = when (command) {
            is MessagingControllerCommands.PendingMoveOrCopy -> command.newUidMap?.keys ?: command.uids.orEmpty()
            is MessagingControllerCommands.PendingMoveAndMarkAsRead -> command.newUidMap.keys
            is MessagingControllerCommands.PendingSetFlag -> command.uids
            is MessagingControllerCommands.PendingDelete -> command.uids
            else -> emptyList()
        }
        return HeldMailAction(
            HeldMailAction.Key(account.toString(), folderId, command.databaseId, revision(command)),
            operation(command), disposition(command), command.sourceServerId, command.destinationServerId, uids.firstOrNull(), uids.size,
        )
    }

    fun discard(folderId: Long, key: HeldMailAction.Key): HeldDiscardResult = store.database.execute(true) { db ->
        if (!store.getFolder(folderId).exists()) return@execute HeldDiscardResult.CHANGED
        db.rawQuery("SELECT command, data FROM pending_commands WHERE id = ?", arrayOf(key.id.toString())).use { cursor ->
            if (!cursor.moveToFirst()) return@execute HeldDiscardResult.ALREADY_ABSENT
            val name = cursor.getString(0)
            val raw = cursor.getString(1)
            val entry = serializer.unserialize(key.id, name, raw)
            val empty = unreadableEmpty(entry)
            if (empty != null) {
                val current = describeEmpty(db, key.account, folderId, entry, empty, createKey = false, raw = raw)
                if (current?.key != key) return@execute HeldDiscardResult.CHANGED
                db.delete("account_extra_values", "name = ?", arrayOf(LocalStore.EMPTY_REVIEW_PREFIX + key.id))
            } else {
                val command = entry as? PendingFolderMutation
                if (command == null || !command.needsReview || !command.affects(folderId) || command.reviewId == null ||
                    revision(command) != key.revision) return@execute HeldDiscardResult.CHANGED
                if (command.transferStarted) {
                    // The command may be the only record of COPYUID or an ambiguous submission.
                    // Archive that existing journal outside the replay queue in the same account transaction.
                    val receipt = ContentValues().apply {
                        put("name", "reviewedTransfer/" + command.reviewId)
                        put("value_text", raw)
                    }
                    db.insertOrThrow("account_extra_values", null, receipt)
                }
            }
            val removed = db.delete("pending_commands", "id = ? AND command = ? AND data = ?",
                arrayOf(key.id.toString(), name, raw))
            check(removed == 1) { "Queued action changed during discard" }
            HeldDiscardResult.REMOVED
        }
    }

    private data class EmptyTarget(val operation: HeldMailAction.Operation, val folder: Long, val serverId: String?)

    private fun unreadableEmpty(entry: MessagingControllerCommands.PendingCommand): EmptyTarget? = when (entry) {
        is MessagingControllerCommands.PendingEmptySpam -> if (IncomingMailboxScope.isUnreadableEmptyTarget(
                entry.folderId, entry.folderServerId, entry.mailboxScope,
            )) EmptyTarget(HeldMailAction.Operation.EMPTY_SPAM, entry.folderId, entry.folderServerId) else null
        is MessagingControllerCommands.PendingEmptyTrash -> if (IncomingMailboxScope.isUnreadableEmptyTarget(
                entry.folderId, entry.folderServerId, entry.mailboxScope,
            )) EmptyTarget(HeldMailAction.Operation.EMPTY_TRASH, entry.folderId, entry.folderServerId) else null
        else -> null
    }

    private fun describeEmpty(
        db: SQLiteDatabase, accountId: String, folder: Long, entry: MessagingControllerCommands.PendingCommand,
        target: EmptyTarget, createKey: Boolean, raw: String? = null,
    ): HeldMailAction? {
        val folders = db.rawQuery("SELECT id, server_id FROM folders WHERE id IN (?, ?)",
            arrayOf(folder.toString(), target.folder.toString())).use { cursor ->
            buildMap<Long, String?> { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getString(1)) }
        }
        if (!folders.containsKey(folder)) return null
        val orphaned = target.folder <= 0 || target.serverId.isNullOrEmpty() || folders[target.folder] != target.serverId
        if (!orphaned && target.folder != folder) return null
        val account = currentAccount()?.takeIf { it.id.toString() == accountId } ?: return null
        val id = entry.databaseId
        val data = raw ?: db.rawQuery("SELECT data FROM pending_commands WHERE id = ? AND command = ?",
            arrayOf(id.toString(), entry.commandName)).use { if (it.moveToFirst()) it.getString(0) else return null }

        // An identical row may reuse the same INTEGER PRIMARY KEY. Keep its random generation in
        // the account transaction, outside the opaque incoming row. Listing never rewrites the payload.
        val marker = LocalStore.EMPTY_REVIEW_PREFIX + id
        val generation = db.rawQuery("SELECT value_text FROM account_extra_values WHERE name = ?", arrayOf(marker)).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: if (!createKey) return null else UUID.randomUUID().toString().also {
            db.insertOrThrow("account_extra_values", null, ContentValues().apply { put("name", marker); put("value_text", it) })
        }
        val scope = serializer.scopeJson(IncomingMailboxScope(account))
        val roleFolder = if (target.operation == HeldMailAction.Operation.EMPTY_SPAM) account.spamFolderId else account.trashFolderId
        val revision = MessageDigest.getInstance("SHA-256").apply {
            for (value in listOf(reviewer ?: "local-ui", accountId, folder.toString(), id.toString(), generation, entry.commandName,
                    orphaned.toString(), folders[folder]?.let { "+$it" } ?: "-", roleFolder.toString(), scope, data)) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                update(':'.code.toByte())
                update(bytes)
            }
        }.digest()
        val key = HeldMailAction.Key(accountId, folder, id, android.util.Base64.encodeToString(revision, android.util.Base64.NO_WRAP))
        val disposition = if (orphaned) HeldMailAction.Disposition.ORIGINAL_FOLDER_UNAVAILABLE else HeldMailAction.Disposition.UNREADABLE_MAILBOX
        return HeldMailAction(key, target.operation, disposition, null, null, null, 0)
    }

    private fun revision(command: PendingFolderMutation): String {
        val record = command.commandName + "\n" + serializer.serialize(command)
        val bytes = MessageDigest.getInstance("SHA-256").digest(record.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun operation(command: PendingFolderMutation): HeldMailAction.Operation = when (command) {
        is MessagingControllerCommands.PendingDelete -> HeldMailAction.Operation.DELETE
        is MessagingControllerCommands.PendingMoveOrCopy ->
            if (command.isCopy) HeldMailAction.Operation.COPY else HeldMailAction.Operation.MOVE
        is MessagingControllerCommands.PendingMoveAndMarkAsRead -> HeldMailAction.Operation.MOVE
        is MessagingControllerCommands.PendingExpunge -> HeldMailAction.Operation.EXPUNGE
        is MessagingControllerCommands.PendingMarkAllAsRead -> HeldMailAction.Operation.MARK_FOLDER_READ
        is MessagingControllerCommands.PendingSetFlag -> if (command.flag == app.smallthings.email.core.common.mail.Flag.SEEN) {
            if (command.newState) HeldMailAction.Operation.READ else HeldMailAction.Operation.UNREAD
        } else HeldMailAction.Operation.FLAG
        else -> error("Unknown held folder action")
    }

    private fun disposition(command: PendingFolderMutation): HeldMailAction.Disposition {
        if (!command.transferStarted) return HeldMailAction.Disposition.UNCONFIRMED
        if (command.transferWithoutUidMap) return HeldMailAction.Disposition.TRANSFER_ACKNOWLEDGED
        val received = command.movedUids ?: return HeldMailAction.Disposition.TRANSFER_UNCERTAIN
        val expected = when (command) {
            is MessagingControllerCommands.PendingMoveOrCopy -> command.newUidMap?.keys
            is MessagingControllerCommands.PendingMoveAndMarkAsRead -> command.newUidMap?.keys
            else -> null
        }
        return if (received.isNotEmpty() && received.keys == expected && received.values.toSet().size == received.size &&
            command.movedUidValidity != null) HeldMailAction.Disposition.TRANSFER_ACKNOWLEDGED
            else HeldMailAction.Disposition.PARTIAL_RECEIPT
    }
}
