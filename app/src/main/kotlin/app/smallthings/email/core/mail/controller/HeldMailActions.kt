package app.smallthings.email.legacy.controller

import app.smallthings.email.feature.search.sql.StoreSql
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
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
        buildList {
            var after: Long? = null
            do {
                val block = readPage(db, account.toString(), folderId, after, 25)
                addAll(block.actions)
                after = block.nextAfterId
            } while (after != null)
        }
    }

    data class Page(val actions: List<HeldMailAction>, val nextAfterId: Long?)

    fun page(account: AccountId, folderId: Long, afterId: Long, limit: Int): Page? = store.database.execute(true) { db ->
        require(afterId >= 0 && limit in 1..25)
        if (!store.getFolder(folderId).exists()) return@execute null
        readPage(db, account.toString(), folderId, afterId, limit)
    }

    private class Row(val id: Long, val commandName: String, val data: String) {
        fun project(folder: Long, generation: String? = null) =
            PendingCommandSerializer.reviewV1(id, commandName, data, folder, generation)
    }

    private fun readPage(db: SQLiteDatabase, account: String, folder: Long, after: Long?, limit: Int): Page {
        // LIMIT counts queue rows, not matches. Never decode or bind the lookahead row.
        val rows = ArrayList<Row>(limit)
        val count = (limit + 1).toString()
        val query = if (after == null) StoreSql.FIRST else StoreSql.NEXT
        val args = if (after == null) arrayOf(count) else arrayOf(after.toString(), count)
        val more = db.rawQuery(query.sql, args).use { cursor ->
            while (rows.size < limit && cursor.moveToNext()) {
                rows += Row(cursor.getLong(0), cursor.getString(1), cursor.getString(2))
            }
            rows.size == limit && cursor.moveToNext()
        }
        val actions = rows.mapNotNull { row ->
            var fields = row.project(folder) ?: return@mapNotNull null
            if (fields.isEmpty()) {
                // Bind before publishing the confirmation. A recycled row ID alone is never authority.
                fields = checkNotNull(row.project(folder, UUID.randomUUID().toString()))
                check(fields.size == 8)
                val changed = StoreSql.BIND_REVIEW.change(db, checkNotNull(fields[6]), row.id, row.commandName, row.data)
                check(changed == 1) { "Queued action changed during binding" }
            }
            if (fields.size == 3) return@mapNotNull describeEmpty(db, account, folder, row, emptyTarget(fields), true)
            check(fields.size == 8)
            HeldMailAction(HeldMailAction.Key(account, folder, row.id, HeldReviewDigest.ordinary(row.commandName, checkNotNull(fields[6]))),
                HeldMailAction.Operation.entries[checkNotNull(fields[0]).toInt()], HeldMailAction.Disposition.entries[checkNotNull(fields[1]).toInt()],
                fields[2], fields[3], fields[4], checkNotNull(fields[5]).toInt())
        }
        return Page(actions, if (more) rows.last().id else null)
    }

    fun discard(folderId: Long, key: HeldMailAction.Key): HeldDiscardResult = store.database.execute(true) { db ->
        if (!store.getFolder(folderId).exists()) return@execute HeldDiscardResult.CHANGED
        db.rawQuery(StoreSql.ONE.sql, arrayOf(key.id.toString())).use { cursor ->
            if (!cursor.moveToFirst()) return@execute HeldDiscardResult.ALREADY_ABSENT
            val name = cursor.getString(0)
            val raw = cursor.getString(1)
            val entry = Row(key.id, name, raw)
            val fields = entry.project(folderId) ?: return@execute HeldDiscardResult.CHANGED
            if (fields.size == 3) {
                val current = describeEmpty(db, key.account, folderId, entry, emptyTarget(fields), false)
                if (current?.key != key) return@execute HeldDiscardResult.CHANGED
                StoreSql.FORGET_EMPTY_REVIEW.change(db, key.id)
            } else {
                if (fields.size != 8 || HeldReviewDigest.ordinary(name, checkNotNull(fields[6])) != key.revision) {
                    return@execute HeldDiscardResult.CHANGED
                }
                fields[7]?.let { generation ->
                    // The command may be the only record of COPYUID or an ambiguous submission.
                    // Archive that existing journal outside the replay queue in the same account transaction.
                    StoreSql.MARK.insert(db, "reviewedTransfer/" + generation, raw)
                }
            }
            val removed = StoreSql.DISCARD.change(db, key.id, name, raw)
            check(removed == 1) { "Queued action changed during discard" }
            HeldDiscardResult.REMOVED
        }
    }

    private data class EmptyTarget(val operation: HeldMailAction.Operation, val folder: Long, val serverId: String?)

    private fun emptyTarget(fields: Array<out String?>) = EmptyTarget(
        HeldMailAction.Operation.entries[checkNotNull(fields[0]).toInt()], checkNotNull(fields[1]).toLong(), fields[2],
    )

    private fun describeEmpty(
        db: SQLiteDatabase, accountId: String, folder: Long, entry: Row, target: EmptyTarget, createKey: Boolean,
    ): HeldMailAction? {
        val (disposition, displayServerId) = db.rawQuery(StoreSql.TARGETS.sql,
            arrayOf(folder.toString(), target.folder.toString())).use { cursor ->
            val found = cursor.moveToFirst()
            val matched = found && !target.serverId.isNullOrEmpty() && cursor.getString(1) == target.serverId
            val action = PendingCommandSerializer.emptyReviewV1(folder, target.folder, found, matched)
            val result = HeldMailAction.Disposition.entries.getOrNull(action) ?: return null
            result to cursor.getString(0)
        }
        val account = currentAccount()?.takeIf { it.id.toString() == accountId } ?: return null

        // An identical row can recycle an INTEGER PRIMARY KEY. Its generation
        // belongs to the account transaction, not the raw provider record.
        val id = entry.id
        val generation = db.rawQuery(StoreSql.READ_EMPTY_REVIEW.sql, arrayOf(id.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: if (!createKey) return null else UUID.randomUUID().toString().also {
            StoreSql.MARK_EMPTY_REVIEW.insert(db, id, it)
        }
        val scope = serializer.scopeJson(IncomingMailboxScope(account))
        val roleFolder = if (target.operation == HeldMailAction.Operation.EMPTY_SPAM) account.spamFolderId else account.trashFolderId
        val revision = HeldReviewDigest.empty(
            entry.commandName, entry.data, id, folder, generation, reviewer, accountId, displayServerId,
            roleFolder, scope, disposition == HeldMailAction.Disposition.ORIGINAL_FOLDER_UNAVAILABLE,
        )
        val key = HeldMailAction.Key(accountId, folder, id, revision)
        return HeldMailAction(key, target.operation, disposition, null, null, null, 0)
    }

}

// Keep byte conversion and cryptography with the platform. Rust selects both
// the field sequence and whether each field participates in length framing.
internal object HeldReviewDigest {
    private val ordinaryRecipe by lazy { PendingCommandSerializer.reviewRecipeV1(false) }
    private val emptyRecipe by lazy { PendingCommandSerializer.reviewRecipeV1(true) }

    fun ordinary(operation: String, canonical: String): String = digest(ordinaryRecipe, operation, "\n", canonical)

    fun empty(
        operation: String, payload: String, id: Long, folder: Long, generation: String, reviewer: String?,
        account: String, displayServerId: String?, roleFolder: Long?, scope: String, orphaned: Boolean,
    ): String = digest(
        emptyRecipe, operation, payload, id.toString(), folder.toString(), generation,
        reviewer ?: "local-ui", account, displayServerId?.let { "+$it" } ?: "-", roleFolder.toString(),
        scope, orphaned.toString(),
    )

    private fun digest(recipe: String, vararg fields: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val prefixed = when (recipe[0]) { 'r' -> false; 'f' -> true; else -> error("Invalid review recipe") }
        for (i in 1 until recipe.length) {
            val bytes = fields[recipe[i] - 'a'].toByteArray(Charsets.UTF_8)
            if (prefixed) {
                digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                digest.update(':'.code.toByte())
            }
            digest.update(bytes)
        }
        return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    }
}
