package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.feature.account.AccountId

internal object InboxLoading {
    init { MailNativeLibrary.load() }
    const val SYNC = 1
    const val SEARCH = 2
    const val LOADING = 1
    const val NEXT = 2

    external fun refresh(manual: Boolean, performed: Boolean, folder: Boolean, accounts: Boolean,
                         push: Boolean, supported: Boolean, remote: Boolean): Int
    external fun footer(loaded: Boolean, manual: Boolean, folder: Boolean, account: Boolean,
                        loading: Boolean, more: Boolean): Int
    external fun remoteV1(word: Long, event: Int, first: Int, second: Int): Long
    external fun progress(completed: Int, total: Int, maximum: Int): Int

    const val LOCAL_ROWS_PENDING = 0
    const val LOCAL_ROWS_OTHER = 1
    const val LOCAL_ROWS_EMPTY_UNSYNCED = 2
    // A negative receipt requests a requery; zero leaves this settlement pending.
    external fun recoverLocalV1(consumed: Long, settled: Long, rows: Int): Long
    external fun publishLocalV1(state: LongArray, event: Int, owner: Long, facts: Int): Boolean

    external fun projectionSlotsV1(count: Int, first: Int, second: Int): IntArray
    external fun projectionBindV1(ledger: Int, count: Int, mapping: Long, sameList: Boolean, sameStyle: Boolean,
                                  active: Boolean, checked: Boolean): Int
    external fun projectionInspectV1(ledger: Int, earlier: Int, available: Int, different: Int,
                                     changed: Boolean, pruneChanged: Boolean): Long
    external fun projectionRefreshV1(ledger: Int, revised: Int, evicted: Int): Int
}

internal class InboxPublication {
    private val state = LongArray(4)

    val revision get() = state[2]
    fun owns(ticket: Long): Boolean = ticket != 0L && ticket == state[0] && state[3] != 0L

    fun issue(force: Boolean, equal: Boolean): Long {
        val facts = (if (force) 1 else 0) or (if (equal) 2 else 0)
        return if (step(0, 0, facts)) state[0] else 0L
    }
    fun prepare(ticket: Long) = step(1, ticket)
    fun publish(ticket: Long) = step(2, ticket)
    fun fail(ticket: Long) = step(3, ticket)
    fun retryCandidate(): Long {
        val ticket = state[0]
        return if (step(4, ticket)) ticket else 0L
    }
    fun detach() { step(5, state[0]) }
    fun retry(failed: Long): Long = if (step(6, failed)) state[0] else 0L

    private fun step(event: Int, ticket: Long, facts: Int = 0): Boolean =
        InboxLoading.publishLocalV1(state, event, ticket, facts)
}

/** Wire adapter for the Mail selection reducer. Message contents never cross this boundary. */
internal object InboxSelection {
    enum class Change { Keep, Toggle, Add, Remove, All, Restore }
    data class Membership(val ids: Set<Long> = emptySet(), val messageCount: Int = 0)

    private external fun publishV1(
        change: Int, grouped: Boolean, previous: Boolean, rows: LongArray, proof: LongArray?,
    ): LongArray?

    private external fun toolbar(scope: Int, available: Int, rows: LongArray, orderFlags: Boolean): Int

    // Immutable Rust publication. Iteration drives bulk actions and saved state;
    // RecyclerView can query the same snapshot without crossing JNI on bind.
    private class IndexedIds(private val words: LongArray) : AbstractSet<Long>() {
        override val size = (words.size - 1) / 3

        override fun iterator() = object : LongIterator() {
            private var at = 1
            override fun hasNext() = at <= size
            override fun nextLong(): Long {
                if (!hasNext()) throw NoSuchElementException()
                return words[at++]
            }
        }

        override fun contains(element: Long): Boolean {
            val slots = size * 2
            // Unsigned high 31 bits of the same wrapping product as inbox_selection::slot.
            var at = ((element * -7046029254386353131L) ushr 33).toInt() % slots
            while (true) {
                val index = words[1 + size + at].toInt()
                if (index == 0) return false
                if (words[index] == element) return true
                if (++at == slots) at = 0
            }
        }
    }

    fun membership(
        change: Change,
        grouped: Boolean,
        previousGrouping: Boolean,
        candidates: Set<Long> = emptySet(),
        target: Long? = null,
        saved: MessageListSelection.SavedRows? = null,
        find: (Long) -> MessageListItem?,
    ): Membership {
        val extra = target?.takeUnless { it in candidates }
        val size = saved?.ids?.size ?: Math.addExact(candidates.size, if (extra == null) 0 else 1)
        val rows = LongArray(Math.addExact(1, Math.multiplyExact(3, size)))
        val proofs = saved?.let { LongArray(Math.multiplyExact(6, size)) }
        rows[0] = candidates.size.toLong()
        fun capture(index: Int, id: Long) {
            val offset = 1 + 3 * index
            rows[offset] = id // Rust checks every saved ID, including absent rows.
            val item = find(id) ?: return
            rows[offset + 1] = item.threadCount.toLong()
            var flags = 1L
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
        if (saved != null) {
            saved.ids.forEachIndexed { index, id -> capture(index, id) }
        } else {
            candidates.forEachIndexed { index, id -> capture(index, id) }
            if (extra != null) capture(candidates.size, extra)
        }
        MailNativeLibrary.load()
        val result = publishV1(change.ordinal, grouped, previousGrouping, rows, proofs) ?: return Membership()
        if (result.size % 3 != 1 || result.size > rows.size || grouped != previousGrouping) return Membership()
        val count = result[0]
        val n = if (result.size == 1) candidates.size else (result.size - 1) / 3
        if (n == 0 || count < n || count > Int.MAX_VALUE || (!grouped && count != n.toLong())) return Membership()
        if (result.size == 1) {
            return if (n == size && saved == null) Membership(candidates, count.toInt()) else Membership()
        }
        // Private immutable wire: verify once before exposing it. Exactly N occupied
        // slots out of 2N guarantees every probe reaches a zero; check before narrowing.
        var occupied = 0
        for (i in 1 + n until result.size) {
            val slot = result[i]
            if (slot < 0L || slot > n) return Membership()
            if (slot != 0L) occupied++
        }
        return if (occupied == n) Membership(IndexedIds(result), count.toInt()) else Membership()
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

    private external fun rowCommand(request: Int, outbox: Boolean, row: Long, capabilities: Long): Int
    private const val NEED_CAPABILITIES = -1

    fun command(bit: Int) = Action.entries.firstOrNull { it.bit == bit }

    /** A row gesture or keyboard shortcut targets one message, not the contextual multi-selection. */
    fun singleRowAction(request: Action, row: MessageListItem, folderOutbox: Boolean, capabilities: (AccountId) -> Long): Action? {
        MailNativeLibrary.load()
        val facts = row.toolbarWord(0L)
        val result = rowCommand(request.bit, folderOutbox, facts, -1L)
        if (result != NEED_CAPABILITIES) return command(result)
        return command(rowCommand(request.bit, folderOutbox, facts, capabilities(row.account.id)))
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
        flagOrder: LongArray? = null,
        capabilities: (AccountId) -> Long,
    ): Int {
        // Exact account equality, including accounts with equal display names or folder IDs.
        val accounts = mutableMapOf<AccountId, Long>()
        val rows = flagOrder ?: LongArray(selected.size)
        require(rows.size == selected.size)
        selected.forEachIndexed { index, row ->
            rows[index] = row.toolbarWord(accounts.getOrPut(row.account.id) {
                val caps = if (flagOrder == null) capabilities(row.account.id) else 0L
                (accounts.size.toLong() shl 32) or caps
            })
        }
        var scope = 0
        if (singleAccount) scope = scope or 1
        if (outbox) scope = scope or 2
        if (archiveFolder) scope = scope or 4
        if (spamFolder) scope = scope or 8
        if (grouped) scope = scope or 16
        MailNativeLibrary.load()
        return toolbar(scope, available, rows, flagOrder != null)
    }
}
