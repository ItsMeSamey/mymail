package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.feature.account.AccountId

/** Wire adapter for the Mail selection reducer. Message contents never cross this boundary. */
internal object InboxSelection {
    enum class Change { Keep, Toggle, Add, Remove, All, Restore }
    data class Membership(val ids: Set<Long> = emptySet(), val messageCount: Int = 0)

    private external fun reduce(
        change: Int, grouped: Boolean, previous: Boolean, rows: LongArray, proof: LongArray?,
    ): LongArray

    private external fun toolbar(scope: Int, available: Int, rows: LongArray): Int

    fun membership(
        change: Change,
        grouped: Boolean,
        previousGrouping: Boolean,
        candidates: Collection<Long>,
        selected: Set<Long>,
        target: Long? = null,
        saved: MessageListSelection.SavedRows? = null,
        find: (Long) -> MessageListItem?,
    ): Membership {
        val rows = LongArray(Math.addExact(1, Math.multiplyExact(3, candidates.size)))
        val proofs = saved?.let { LongArray(Math.multiplyExact(6, candidates.size)) }
        val includePrevious = selected.isNotEmpty() && change != Change.All && change != Change.Restore
        candidates.forEachIndexed { index, id ->
            val item = find(id) ?: return@forEachIndexed
            val offset = 1 + 3 * index
            rows[offset] = id
            rows[offset + 1] = item.threadCount.toLong()
            var flags = 1L
            if (includePrevious && id in selected) flags = flags or 2L
            if (id == target) flags = flags or 4L
            if (saved != null && proofs != null) {
                if (saved.references[index] == item.messageReference.toIdentityString()) flags = flags or 8L
                val proof = 6 * index
                proofs[proof] = saved.databaseIds[index]
                proofs[proof + 1] = item.databaseId
                proofs[proof + 2] = saved.epochs[index]
                proofs[proof + 3] = item.uidValidity
                proofs[proof + 4] = saved.roots?.get(index) ?: 0L
                proofs[proof + 5] = item.threadRoot
            }
            rows[offset + 2] = flags
        }
        MailNativeLibrary.load()
        val result = reduce(change.ordinal, grouped, previousGrouping, rows, proofs)
        // A full result can reuse the adapter's immutable ID set (particularly common for Select All).
        val ids = if (result.size - 1 == candidates.size && candidates is Set<Long>) candidates else {
            buildSet(result.size - 1) { for (i in 1 until result.size) add(result[i]) }
        }
        return Membership(ids, result[0].toInt())
    }

    const val CAN_MOVE = 32L
    const val CAN_COPY = 64L
    const val HAS_ARCHIVE = 128L
    const val HAS_SPAM = 256L

    enum class Action(val menuId: Int, val bit: Int) {
        Delete(R.id.delete, 1), SelectAll(R.id.select_all, 2), Read(R.id.mark_as_read, 4),
        Unread(R.id.mark_as_unread, 8), Flag(R.id.flag, 16), Unflag(R.id.unflag, 32),
        Plain(R.id.open_as_plain_text, 64), Move(R.id.move, 128), Copy(R.id.copy, 256),
        Archive(R.id.archive, 512), Spam(R.id.spam, 1024), Drafts(R.id.move_to_drafts, 2048),
    }

    /** A row gesture or keyboard shortcut targets one message, not the contextual multi-selection. */
    fun singleRowAction(request: Action, row: MessageListItem, folderOutbox: Boolean, capabilities: (AccountId) -> Long): Action? {
        val inverse = when (request) {
            Action.Flag -> Action.Unflag
            Action.Read -> Action.Unread
            Action.Move, Action.Copy, Action.Archive, Action.Spam, Action.Delete -> null
            else -> return null
        }
        val caps = if (inverse != null || request == Action.Delete || folderOutbox || row.isInOutbox) 0L else capabilities(row.account.id)
        MailNativeLibrary.load()
        val mask = toolbar(if (folderOutbox) 3 else 1, 1, longArrayOf(row.toolbarWord(caps)))
        return if (mask and request.bit != 0) request else inverse?.takeIf { mask and it.bit != 0 }
    }

    private fun MessageListItem.toolbarWord(ownerBits: Long): Long {
        var flags = ownerBits
        if (isRead) flags = flags or 1L
        if (isStarred) flags = flags or 2L
        if (threadCount > 1) flags = flags or 4L
        if (folderId == account.draftsFolderId) flags = flags or 8L
        if (isInOutbox) flags = flags or 16L
        return flags
    }

    fun actions(
        selected: List<MessageListItem>, available: Int, grouped: Boolean,
        singleAccount: Boolean, outbox: Boolean, archiveFolder: Boolean, spamFolder: Boolean,
        capabilities: (AccountId) -> Long,
    ): Int {
        // Exact account equality, including accounts with equal display names or folder IDs.
        val accounts = mutableMapOf<AccountId, Long>()
        val rows = LongArray(selected.size) { index ->
            val row = selected[index]
            row.toolbarWord(accounts.getOrPut(row.account.id) {
                (accounts.size.toLong() shl 32) or capabilities(row.account.id)
            })
        }
        var scope = 0
        if (singleAccount) scope = scope or 1
        if (outbox) scope = scope or 2
        if (archiveFolder) scope = scope or 4
        if (spamFolder) scope = scope or 8
        if (grouped) scope = scope or 16
        MailNativeLibrary.load()
        return toolbar(scope, available, rows)
    }
}
