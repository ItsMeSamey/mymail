package app.smallthings.email.legacy.controller

import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Local Inbox presentation only. A work receipt never confers transport authority. */
internal class InboxSyncStatus {
    data class Mailbox(val accountId: AccountId, val folderId: Long)

    data class Frame(
        val sequence: Long = 0,
        val settled: Long = 0,
        val busy: Boolean = false,
        val folderBusy: Boolean = false,
        val completed: Int = 0,
        val total: Int = 0,
    )

    private val lock = Any()
    private var sequence = 0L
    private val active = mutableSetOf<Work>()
    private val observers = mutableSetOf<Observation>()

    inner class Work internal constructor(internal val mailbox: Mailbox) {
        internal var completed = 0
        internal var total = 0
        internal var updated = 0L
        private var closed = false

        fun start() = change(this) { !closed && active.add(this) }

        fun progress(completed: Int, total: Int) = change(this, numericOnly = true) {
            if (this !in active || (this.completed == completed && this.total == total)) {
                false
            } else {
                this.completed = completed
                this.total = total
                true
            }
        }

        fun finish() = change(this, terminal = true) {
            if (closed) {
                false
            } else {
                closed = true
                active.remove(this)
                true
            }
        }
    }

    inner class Observation internal constructor(
        private val accounts: Set<AccountId>,
        private val folders: Set<Long>,
        internal val displayed: Mailbox?,
    ) {
        internal var settled = 0L
        internal val changes = MutableStateFlow(Frame())
        val frames: StateFlow<Frame> get() = changes

        internal fun includes(mailbox: Mailbox): Boolean =
            mailbox.accountId in accounts && (folders.isEmpty() || mailbox.folderId in folders)

        fun close() {
            synchronized(lock) { observers.remove(this) }
        }
    }

    fun work(mailbox: Mailbox): Work = Work(mailbox)

    fun observe(accounts: Set<AccountId>, folders: Set<Long>, displayed: Mailbox?): Observation =
        synchronized(lock) {
            Observation(accounts.toSet(), folders.toSet(), displayed).also {
                it.changes.value = frame(it)
                observers.add(it)
            }
        }

    private fun frame(observer: Observation): Frame {
        var busy = false
        var selected: Work? = null
        for (work in active) {
            if (!observer.includes(work.mailbox)) continue
            busy = true
            if (work.mailbox == observer.displayed && (selected?.updated ?: -1) < work.updated) {
                selected = work
            }
        }
        return Frame(sequence, observer.settled, busy, selected != null, selected?.completed ?: 0, selected?.total ?: 0)
    }

    private inline fun change(
        work: Work,
        terminal: Boolean = false,
        numericOnly: Boolean = false,
        mutate: () -> Boolean,
    ) {
        val pending = synchronized(lock) {
            if (!mutate()) return
            sequence++
            work.updated = sequence
            if (observers.isEmpty()) return
            observers.mapNotNull { observer ->
                if (!observer.includes(work.mailbox) || (numericOnly && observer.displayed != work.mailbox)) {
                    return@mapNotNull null
                }
                if (terminal) observer.settled = sequence
                observer to frame(observer)
            }
        }
        // Publishing can wake a collector. Never do it under the registry lock.
        // A delayed worker also must never replace a newer retained frame.
        pending.forEach { (observer, next) ->
            observer.changes.update { previous -> if (next.sequence > previous.sequence) next else previous }
        }
    }
}

/** An incomplete widget publication is never used as the next frame's diff baseline. */
internal class InboxSyncPaint {
    private var applied: InboxSyncStatus.Frame? = null
    var ownerRevision: Long = 0
        private set

    fun resetOwner(): Long {
        applied = null
        return ++ownerRevision
    }

    fun begin(): InboxSyncStatus.Frame? = applied.also { applied = null }

    fun complete(frame: InboxSyncStatus.Frame) {
        applied = frame
    }
}
