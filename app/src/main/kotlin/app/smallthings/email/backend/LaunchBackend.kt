package app.smallthings.email.backend

/** Synchronous bindings only; the platform owners execute all effects. */
internal object LaunchBackend {
    init {
        MailNativeLibrary.load()
    }

    /** High word: destination. Low word: number of ordered indices written back. */
    external fun startup(slots: IntArray): Long

    external fun pane(
        savedList: Boolean,
        restoring: Boolean,
        reader: Boolean,
        reference: Boolean,
        split: Boolean,
    ): Int

    // Explicit repr(i32) wire constants. Enum reordering must never grant a destructive shortcut.
    object HomeKey {
        const val CONSUME = 1
        const val PREVIOUS_ARROW = 2
        const val NEXT_ARROW = 3
        const val COMPOSE = 4
        const val CYCLE_SORT = 5
        const val REVERSE_SORT = 6
        const val SELECT = 7
        const val LIST_DELETE = 8
        const val LIST_FLAG = 9
        const val LIST_MOVE = 10
        const val LIST_ARCHIVE = 11
        const val LIST_COPY = 12
        const val LIST_READ = 13
        const val READER_DELETE = 14
        const val READER_FLAG = 15
        const val READER_MOVE = 16
        const val READER_ARCHIVE = 17
        const val READER_COPY = 18
        const val READER_READ = 19
        const val FORWARD = 20
        const val REPLY_ALL = 21
        const val REPLY = 22
        const val PREVIOUS = 23
        const val NEXT = 24
    }

    object HomeRoute {
        const val SYSTEM = 0
        const val CLOSE_DRAWER = 1
        const val FINISH = 2
        const val LIST = 3
        const val COLLAPSE = 4
        const val PLACEHOLDER = 5
        const val UNIFIED_INBOX = 6
        const val OPEN_DRAWER = 7
        const val BACK = 8
    }

    external fun homeKey(mode: Int, reader: Boolean, physical: Int, scalar: Int): Int
    external fun homeRoute(toolbar: Boolean, mode: Int, reader: Boolean, only: Boolean, drawer: Boolean,
                           open: Boolean, search: Boolean, nested: Boolean, account: Boolean, inbox: Boolean): Int

    // Wire order is the repr(i32) Entry enum in mail-backend/src/launch.rs.
    enum class Entry { Unified, DefaultFolder, AccountFolder, Query, Message, SavedSearch }

    external fun entry(
        shortcut: Boolean,
        requested: Boolean,
        known: Boolean,
        unified: Boolean,
        inbox: Boolean,
        query: Boolean,
        message: Boolean,
        saved: Boolean,
    ): Int

    external fun account(explicit: Boolean, active: Boolean, unified: Boolean): Int

    external fun pollingV1(retry: Boolean, pending: Boolean): Int

    /** Milliseconds until eligible, or -1 for disabled periodic checks. */
    external fun periodicDelayV1(minutes: Int, last: Long, now: Long): Long

    private external fun syncRulesV2(): ByteArray
    private val syncRules by lazy { syncRulesV2().also { check(it.size in 137..512) } }
    private val periodicLogs by lazy {
        syncRules.decodeToString(startIndex = 136, throwOnInvalidSequence = true).split('\u0000')
            .also { check(it.size == 6) }
    }

    fun periodicAdvance(stage: Int, accepted: Boolean): Int =
        syncRules[120 + 2 * stage + if (accepted) 1 else 0].toInt()

    fun periodicSkipMessage(stage: Int): String = periodicLogs[stage.inv()]
    external fun syncCompleteV1(progress: IntArray, slot: Int, success: Boolean): Int

    enum class Pull { Check, Metadata, Recheck, Open, Next, VerifyFolder, Eligible, Sync, Confirm, Success, Failure }

    @JvmInline
    value class PullCursor(private val state: Int = 0) {
        val operation get() = Pull.entries[state and 15]
        val succeeded get() = state == Pull.Success.ordinal
        fun advance(ok: Boolean): PullCursor {
            val index = 56 + 2 * state + if (ok) 1 else 0
            return PullCursor(LaunchBackend.syncRules[index].toInt())
        }
    }

    // Finite actions are compiled once in mail_backend::account_state::sync.
    enum class SyncRule(private val base: Int) {
        Folder(0), Admission(16), Completion(24), NewMessage(32), FlagChange(40), Home(48), PeriodicResult(132);

        fun plan(a: Boolean, b: Boolean, c: Boolean = false, d: Boolean = false): Int {
            val index = base + (if (a) 1 else 0) + (if (b) 2 else 0) + (if (c) 4 else 0) + (if (d) 8 else 0)
            return LaunchBackend.syncRules[index].toInt()
        }
    }
}
