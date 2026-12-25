package app.smallthings.email.backend

import app.smallthings.email.legacy.mail.AuthType

/** Wire tags are independent of persisted enum names. No user content or IDs cross JNI. */
internal object ComposerNavigation {
    const val SAVE_OR_DISCARD = 1
    const val WITHOUT_FOLDER = 2
    const val CONFIRM_DISCARD = 3
    const val DISCARD_NEW = 4
    const val FINISH = 5
    const val DEFAULT_FOLDER = 6

    init {
        MailNativeLibrary.load()
    }

    @JvmStatic
    external fun exitRoute(unsaved: Boolean, folder: Boolean, saved: Boolean, editing: Boolean, up: Boolean): Int

    @JvmStatic
    external fun draftPanelV1(sheet: Int, saved: Boolean, up: Boolean): Int

    const val BLOCKED = 0
    const val EXIT_ONLY = 1
    const val EDITABLE = 2

    @JvmStatic
    external fun access(pending: Boolean, initializing: Boolean): Int

    const val CAPTURE = -1
    @JvmStatic external fun activityOwnerV1(request: Int, camera: Int, success: Boolean): Int
    @JvmStatic external fun pickerResultV1(request: Int, attachment: Boolean, usable: Boolean): Int

    @JvmStatic external fun intentImportV1(action: Int): Int

    @JvmStatic external fun shareHeaderV1(
        hasSubject: Boolean, subjectLabel: String, subject: String, dateLabel: String, date: String,
        fromLabel: String, from: String, toLabel: String, to: String, ccLabel: String, cc: String,
    ): String

    const val SWITCH_ACCOUNT = 1
    const val PARK_ACTIVE = 2
    const val RECOVER_PREVIOUS = 4
    const val DETACH_REFERENCE = 8
    const val REPLACE_DRAFT = 16

    @JvmStatic
    external fun senderChange(same: Boolean, editing: Boolean, dirty: Boolean, active: Boolean,
                              previous: Boolean, previousMatches: Boolean): Int

    const val SENDER_EDIT = 1
    const val SIGNATURE_EDIT = 2
    const val USE_SIGNATURE = 4
    const val HTML_SIGNATURE = 8
    const val PREVIEW_SIGNATURE = 16

    @JvmStatic
    external fun senderPresentation(name: Boolean, email: Boolean, signature: Boolean, html: Boolean,
                                    enabled: Boolean, fallbackHtml: Boolean, present: Boolean): Int

    @JvmStatic
    external fun plainText(included: Boolean, quote: Boolean, recipient: Boolean): Boolean

    const val WRITE_START = 0
    const val WRITE_COMPLETE = 1
    const val WRITE_ATTACH = 2
    const val WRITE_PHASE_MASK = 7
    const val WRITE_QUEUED = 2
    const val WRITE_RETRY = 3
    const val WRITE_CLOSE = 6

    // Start supplies the close preference; Complete/Attach supply receipt presence.
    @JvmStatic
    external fun draftWriteV2(state: Int, event: Int, active: Boolean, value: Boolean, edited: Boolean): Int

    const val EDITOR_DIRTY = 1
    const val EDITOR_EDITED = 2
    const val EDITOR_SUBJECT_WARNED = 4
    const val EDITOR_CLOSE_AFTER_SAVE = 8
    const val EDITOR_NAVIGATE_UP = 16
    const val EDITOR_RESTORE = 1
    const val EDITOR_CLOSE = 2
    const val EDITOR_MARK_EDITED = 3
    const val EDITOR_DIRTY_CHANGE = 4
    const val EDITOR_START_SAVE = 5
    const val EDITOR_DRAFT_RECEIPT = 6
    const val EDITOR_CHECK_SUBJECT = 7
    const val EDITOR_EXIT_DIRECTION = 8

    @JvmStatic external fun editorProgressV1(state: Int, event: Int, value: Int): Int

    const val EMPTY = 0
    const val PRESENT = 1
    const val INSPECT_ADDRESSES = 2

    @JvmStatic
    external fun content(dirty: Boolean, body: Boolean, subject: Boolean, attachment: Boolean): Int

    @JvmStatic
    external fun autosave(
        changing: Boolean, subactivity: Boolean, building: Boolean, pending: Boolean,
        dirty: Boolean, account: Boolean, initializing: Boolean, folder: Boolean, missing: Boolean,
    ): Boolean

    // The low three bits select an editor mode; these tags describe source effects.
    const val MODE_MASK = 7
    const val ANSWERED = 8
    const val FORWARDED = 16
    const val METADATA = 32
    const val RECOVER = 64
    const val LOAD = 128

    const val SOURCE_PROCESSED = 256
    const val SOURCE_CONTINUED = 512
    const val SOURCE_PENDING = 1024
    const val SOURCE_DRAFT_PENDING = 2048
    const val SOURCE_CAN_RECOVER = 4096

    const val SOURCE_APPLY = 1
    const val SOURCE_FAIL = 2
    const val SOURCE_RETRY = 3
    const val SOURCE_CONTINUE = 4

    @JvmStatic
    external fun sourceTransitionV1(state: Int, event: Int): Int

    @JvmStatic
    external fun sourceBeginV1(
        requested: Int, external: Boolean, processed: Boolean, restoring: Boolean,
        marked: Boolean, failed: Boolean, continued: Boolean,
    ): Int

    const val SEED_SUBJECT = 1
    const val USE_PARENT = 2
    const val EXTEND_CHAIN = 4

    @JvmStatic
    external fun sourceHeaders(reply: Boolean, vacant: Boolean, subject: Boolean, parent: Boolean): Int

    const val INITIALIZE_SOURCE = 1
    const val REFRESH_QUOTE = 2
    const val REFRESH_DRAFT_ATTACHMENTS = 3
    const val REJECT_DRAFT_ATTACHMENTS = 4
    const val CLOSE_DRAFT = 5
    const val REPORT_SOURCE_FAILURE = 6
    const val RECOVER_SOURCE_FAILURE = 7

    @JvmStatic
    external fun sourceDeliveryV2(
        state: Int, editQuote: Boolean,
        loaded: Boolean, incomplete: Boolean, decoded: Boolean,
    ): Int
}

internal object ComposerFields {
    init { MailNativeLibrary.load() }

    const val OK = 0
    const val TO = 1
    const val CC = 2
    const val BCC = 3
    const val EMPTY = 4

    @JvmStatic external fun tokenRangeV1(bounds: LongArray, cursor: Int, replacementEnd: Int): Long
    @JvmStatic external fun tokenOrderV1(starts: LongArray): Int
    @JvmStatic external fun retainedField(field: Int, cc: Boolean, bcc: Boolean): Int
    @JvmStatic external fun buildReceiptV1(
        attached: Boolean, cancelled: Boolean, message: Boolean, error: Boolean, prompt: Boolean,
    ): Int
    @JvmStatic external fun pickedRow(current: Boolean, count: Int): Int

    @JvmStatic
    external fun subject(source: String?, forward: Boolean): String

    @JvmStatic
    external fun bcc(rows: IntArray, current: Int, tracked: Int, automatic: Boolean): Int

    @JvmStatic
    external fun protectionV2(
        provider: Int, mode: Int, key: Boolean, inline: Boolean, drafts: Boolean, reply: Boolean,
        prefer: Boolean, mutual: Boolean, available: Boolean, confirmed: Boolean, failed: Boolean, pending: Boolean,
        protectSubject: Boolean,
    ): Int

    @JvmStatic
    external fun recipients(
        sending: Boolean, reply: Boolean, needsDestination: Boolean,
        to: Array<String>, cc: Array<String>, anyBcc: Boolean,
        pendingTo: Boolean, pendingCc: Boolean, pendingBcc: Boolean,
    ): Int
}

internal object ImapFolderNameBackend {
    init {
        MailNativeLibrary.load()
    }

    external fun convert(name: String, encodeName: Boolean): String?
}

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

internal object MailNativeLibrary {
    private val loaded by lazy { System.loadLibrary("smallthingz_ui_jni") }

    fun load() = loaded
}

internal object MimeCatalogBackend {
    init {
        MailNativeLibrary.load()
    }

    external fun lookup(key: String, reverse: Boolean): String?
}

internal object SmtpStatusBackend {
    init {
        MailNativeLibrary.load()
    }

    private external fun repliesV1(): ByteArray
    private val replies = repliesV1().also { check(it.size == 601) }

    external fun responseV1(
        input: ByteArray, offset: Int, length: Int, mode: Int, state: IntArray,
    ): Int

    fun reply(code: Int) = SmtpReply(replies[code.coerceIn(0, replies.lastIndex)].toInt())

    external fun ehloV1(line: String): IntArray?
    external fun envelopeV1(address: String, sender: Boolean, utf8: Boolean, eightBit: Boolean): String?

    // Wire results from mail_backend::smtp::wire::AuthPlanV1.
    const val NO_AUTH = 0
    const val PLAIN = 1
    const val LOGIN = 2
    const val CRAM_MD5 = 3
    const val OAUTHBEARER = 4
    const val XOAUTH2 = 5
    const val EXTERNAL = 6
    const val MISSING_PLAIN = -1
    const val MISSING_CRAM_MD5 = -2
    const val MISSING_OAUTH = -3
    const val MISSING_EXTERNAL = -4
    const val NO_OAUTH_PROVIDER = -5

    private external fun authPlanV1(mode: Int, facts: Int): Int

    private val authMechanisms = arrayOf("PLAIN", "LOGIN", "CRAM-MD5", "OAUTHBEARER", "XOAUTH2", "EXTERNAL")

    fun authPlan(authType: AuthType, mechanisms: List<String>, hasOAuth: Boolean): Int {
        val mode = when (authType) {
            AuthType.NONE -> 0
            AuthType.PLAIN -> 1
            AuthType.CRAM_MD5 -> 2
            AuthType.XOAUTH2 -> 3
            AuthType.EXTERNAL -> 4
        }
        var facts = if (hasOAuth) 1 shl authMechanisms.size else 0
        authMechanisms.forEachIndexed { index, name ->
            if (name in mechanisms) facts = facts or (1 shl index)
        }
        return authPlanV1(mode, facts)
    }

    external fun bodyV2(frame: ByteArray, count: Int, cursor: Int, mode: Int): Long

    external fun receiptV1(report: Int, observed: Boolean, charged: Int, limit: Int): Int

    external fun journalReadV1(key: Int): String?
    external fun journalWriteV1(op: Int, limit: Int, db: java.util.function.ToLongBiFunction<String, String>): Boolean
}

// mail_backend::smtp::Reply::wire_v1
@JvmInline
internal value class SmtpReply(private val bits: Int) {
    val negative get() = bits and 1 != 0
    val permanent get() = bits and 2 != 0
    val readyForData get() = bits and 4 != 0
    val completed get() = bits and 8 != 0
}
