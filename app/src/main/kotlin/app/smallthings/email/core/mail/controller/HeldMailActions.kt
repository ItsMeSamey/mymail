package app.smallthings.email.legacy.controller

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
    enum class Operation { DELETE, MOVE, COPY, READ, UNREAD, FLAG, EXPUNGE, MARK_FOLDER_READ }
    enum class Disposition { UNCONFIRMED, TRANSFER_UNCERTAIN, TRANSFER_ACKNOWLEDGED, PARTIAL_RECEIPT }
}

internal enum class HeldDiscardResult { REMOVED, ALREADY_ABSENT, CHANGED }

internal class HeldMailActions(private val store: LocalStore) {
    private val serializer = PendingCommandSerializer.getInstance()

    fun list(account: AccountId, folderId: Long): List<HeldMailAction> = store.database.execute(true) {
        if (!store.getFolder(folderId).exists()) return@execute emptyList()
        store.pendingCommands.mapNotNull { describe(account, folderId, it) }
    }

    data class Page(val actions: List<HeldMailAction>, val nextAfterId: Long?)

    fun page(account: AccountId, folderId: Long, afterId: Long, limit: Int): Page? = store.database.execute(true) {
        require(limit in 1..25)
        if (!store.getFolder(folderId).exists()) return@execute null
        val commands = store.getPendingCommandsAfter(afterId, limit + 1)
        val scanned = commands.take(limit)
        val next = if (commands.size > limit) scanned.last().databaseId else null
        Page(scanned.mapNotNull { describe(account, folderId, it) }, next)
    }

    private fun describe(account: AccountId, folderId: Long, entry: MessagingControllerCommands.PendingCommand): HeldMailAction? {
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
            val command = serializer.unserialize(key.id, name, raw) as? PendingFolderMutation
            if (command == null || !command.needsReview || !command.affects(folderId) || command.reviewId == null ||
                revision(command) != key.revision) return@execute HeldDiscardResult.CHANGED
            if (command.transferStarted) {
                // The command may be the only record of COPYUID or an ambiguous submission.
                // Archive that existing journal outside the replay queue in the same account transaction.
                val receipt = android.content.ContentValues().apply {
                    put("name", "reviewedTransfer/" + command.reviewId)
                    put("value_text", raw)
                }
                db.insertOrThrow("account_extra_values", null, receipt)
            }
            val removed = db.delete("pending_commands", "id = ? AND command = ? AND data = ?",
                arrayOf(key.id.toString(), name, raw))
            check(removed == 1) { "Queued action changed during discard" }
            HeldDiscardResult.REMOVED
        }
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
