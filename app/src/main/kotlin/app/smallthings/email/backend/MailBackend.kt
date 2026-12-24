package app.smallthings.email.backend

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.FetchProfile

// ABI with mail_backend::imap::fetch::step. No Android enum ordinals.
internal object Receive {
    const val REQUEST = 0
    const val PARTIAL = 4
    const val ATOM = 5
    const val FLAG = 7
    const val SEARCH_UID = 8
    const val SELECT = 9
    const val CACHE = 10
    const val POLL = 11
}

/** Rust-owned receive and structure actions cached once, not JNI per IMAP row. */
internal object ImapFetchExchange {
    private val policy = MailBackend.fetchExchangePlans().also { check(it.size == 304) }

    fun reply(facts: Int, size: Int, head: String?): Int {
        // The only tag/control facts that affect the exchange. JVM's case
        // folding agrees with the existing Rust keyword's OK/Kelvin behavior.
        val word = when {
            facts and 3 == 3 && "OK".equals(head, ignoreCase = true) -> 1
            facts and 5 == 0 && "BYE".equals(head, ignoreCase = true) -> 2
            else -> 0
        }
        return policy[(word shl 6) + facts + if (size == 3) 32 else 0].toInt()
    }

    fun literal(section: Int, uid: Int): Int = policy[256 + section + (uid shl 4)].toInt()

    fun delivery(required: Int, observed: Int): Int =
        policy[192 + (required ushr 1) + ((observed ushr 1) shl 2)].toInt()

    fun canAdopt(part: Boolean, partial: Boolean, complete: Boolean): Boolean =
        policy[224 + (if (part) 1 else 0) + (if (partial) 2 else 0) + (if (complete) 4 else 0)].toInt() != 0

    fun node(position: Int, shape: Int, type: String?, detail: String?): Int {
        val leaf = if (shape != 1 && position == 0) {
            when {
                "MESSAGE".equals(type, ignoreCase = true) && "RFC822".equals(detail, ignoreCase = true) -> 2
                "TEXT".equals(type, ignoreCase = true) -> 1
                else -> 0
            }
        } else 0
        return policy[232 + shape + (if (position > 0) 4 else 0) + (leaf shl 3)].toInt()
    }
}

internal object MailBackend {
    private external fun discoverImapV1(
        input: java.io.InputStream, output: java.io.OutputStream, detailed: Boolean,
    ): Array<String>?

    fun discoverImap(input: java.io.InputStream, output: java.io.OutputStream, detailed: Boolean): Array<String> {
        MailNativeLibrary.load()
        return discoverImapV1(input, output, detailed) ?: throw java.io.IOException("IMAP mailbox discovery failed")
    }

    private external fun imapPlanV1(ids: LongArray, tokenByteBudget: Long): String?

    private external fun imapSearchV1(query: String?, mode: Int, required: Int, forbidden: Int): String?
    private external fun imapReceiptV2(atoms: Array<String>, facts: LongArray, bound: Boolean): LongArray?
    private external fun imapIdleV2(state: LongArray, count: Int, armed: Long, now: Long, op: Long): Long
    private external fun imapIdleTransitionsV1(): ByteArray
    private external fun imapPushV1(actions: ByteArray, app: Boolean, system: Boolean, online: Boolean,
        alarm: Boolean, reconnect: Boolean): Int
    private external fun imapFolderPushV1(rows: ByteArray, limit: Int): Int
    private external fun imapRetryV1(reason: Int): Long

    private external fun imapPageV1(
        remaining: Int, expected: Long, selected: Long, local: Long, headers: Int, structures: Int,
    ): Int

    fun searchWindow(
        count: Int, expected: Long, selected: Long?, local: Long? = null, headers: Int = -1, structures: Int = -1,
    ): Int {
        MailNativeLibrary.load()
        val cached = if (local == 0L) -1L else local ?: 0L
        val ready = imapPageV1(count, expected, selected ?: -1L, cached, headers, structures)
        if (ready < 0) throw MessagingException("Mailbox identity changed")
        return ready
    }

    private external fun imapEffectV1(phase: Int, first: Boolean, second: Boolean): Int

    private fun transferEffect(phase: Int, first: Boolean, second: Boolean = false): Int {
        MailNativeLibrary.load()
        return imapEffectV1(phase, first, second)
    }

    private external fun imapCommandV1(kind: Int, a: Int, b: Int, text: String?): String?

    private fun command(kind: Int, text: String? = null, a: Int = 0, b: Int = 0): String {
        MailNativeLibrary.load()
        return checkNotNull(imapCommandV1(kind, a, b, text))
    }

    private val setup by lazy { command(15).also { check(it.length == 32 && it.all { action -> action.code <= 8 }) } }
    fun session(phase: Int, first: Boolean, second: Boolean = false) =
        setup[(phase - 10) * 4 + (if (first) 1 else 0) + (if (second) 2 else 0)].code

    private val acknowledgements by lazy { command(16).also { check(it.length == 42) } }

    fun statusReceipt(tag: Int, handler: Boolean, accepted: Boolean): Int =
        acknowledgements[tag + (if (handler) 4 else 0) + (if (accepted) 8 else 0)].code

    fun keepAfterForeignTag(tagged: Boolean, countChange: Boolean): Boolean =
        acknowledgements[16 + (if (tagged) 1 else 0) + (if (countChange) 2 else 0)].code == 1

    fun idleReceipt(matches: Boolean, accepted: Boolean, continuation: Boolean, change: Boolean): Int =
        acknowledgements[20 + (if (matches) 1 else 0) + (if (accepted) 2 else 0) +
            (if (continuation) 4 else 0) + (if (change) 8 else 0)].code

    private external fun imapResultsV1(
        mode: Int, base: Int, count: Int, last: Boolean, packet: LongArray, rows: Array<LongArray?>?,
    ): Int

    fun projectSearch(mode: Int, base: Int, count: Int, last: Boolean, packet: LongArray, rows: Array<LongArray?>?) {
        MailNativeLibrary.load()
        when (imapResultsV1(mode, base, count, last, packet, rows)) {
            0 -> Unit
            1 -> throw MessagingException("Incomplete UID search response")
            2 -> throw MessagingException("Missing or ambiguous UID search response")
            3 -> throw MessagingException("Invalid UID search response")
            4 -> throw MessagingException("Ambiguous draft identity search response")
            5 -> throw ArithmeticException("integer overflow")
            else -> error("Invalid UID search receipt")
        }
    }

    fun draftHeaderReceipt(state: Int, usable: Boolean): Int =
        acknowledgements[36 + state * 2 + (if (usable) 1 else 0)].code

    fun namespace(prefix: String, delimiter: String?): String? {
        MailNativeLibrary.load()
        return imapCommandV1(13, prefix.length, 0, prefix + delimiter.orEmpty())
    }

    fun controls(packet: String, count: Int) = command(14, packet, count).also { check(it.length == count) }

    // Only fixed labels may be logged. Never send command arguments, response
    // text or authentication data to the native diagnostic dictionary.
    private val diagnostics by lazy { command(12).split(' ') }
    private val verbs by lazy { diagnostics.drop(5).toHashSet() }
    fun diagnosticCommand(command: String?): String =
        command?.substringBefore(' ')?.takeIf { it in verbs } ?: "[command]"

    fun diagnosticStatus(first: Any?): String {
        if (first is String) for (index in 0..4) {
            val label = diagnostics[index]
            if (label.equals(first, ignoreCase = true)) return label
        }
        return "data"
    }

    fun wireTarget(wire: String) = command(0, wire)
    fun select(wire: String, write: Boolean) = command(if (write) 1 else 2, wire)
    fun status(wire: String) = command(3, wire)
    fun create(wire: String, role: Int, special: Boolean) = command(4, wire, role, if (special) 1 else 0)
    fun listing(prefix: String, subscribed: Boolean, special: Boolean) =
        command(if (subscribed) 6 else 5, prefix, b = if (special) 1 else 0)
    fun searchCount(flagged: Boolean) = command(if (flagged) 8 else 7)
    fun highestUid() = command(9)
    fun searchRange(start: Int, end: Int, date: String?) = command(10, date, start, end)
    fun directMove(supported: Boolean) = when (transferEffect(0, supported)) {
        1 -> true
        2 -> false
        else -> error("Invalid move action")
    }
    fun deleteAfterCopy(receipt: Boolean, complete: Boolean) = transferEffect(1, receipt, complete) == 3
    fun expunge(uidPlus: Boolean, allowFull: Boolean) = transferEffect(2, uidPlus, allowFull)

    fun older(endExclusive: Int, page: Int, date: String?): String? {
        MailNativeLibrary.load()
        return imapCommandV1(11, endExclusive, page, date)
    }

    private external fun imapReplyV1(
        head: String?, key: String?, tagged: Boolean, length: Int, children: Int, third: Int, value: Long,
    ): Int

    fun reply(head: String?, key: String?, tagged: Boolean, length: Int, children: Int, third: Int, value: Long): Int {
        MailNativeLibrary.load()
        return imapReplyV1(head, key, tagged, length, children, third, value)
    }

    private external fun imapReadV2(
        input: ByteArray, offset: Int, length: Int, word: String?, tape: LongArray,
    ): Int

    fun readImap(input: ByteArray, offset: Int, length: Int, word: String?, tape: LongArray): Int {
        MailNativeLibrary.load()
        return imapReadV2(input, offset, length, word, tape)
    }

    fun idle(state: LongArray, count: Int, armed: Long, now: Long, op: Long): Long {
        MailNativeLibrary.load()
        return imapIdleV2(state, count, armed, now, op)
    }

    fun idleTransitions(): ByteArray {
        MailNativeLibrary.load()
        return imapIdleTransitionsV1().also { check(it.size == 112) }
    }

    fun push(actions: ByteArray, app: Boolean, system: Boolean, online: Boolean, alarm: Boolean, reconnect: Boolean): Int {
        MailNativeLibrary.load()
        return imapPushV1(actions, app, system, online, alarm, reconnect)
    }

    fun folderPush(rows: ByteArray, limit: Int): Boolean {
        MailNativeLibrary.load()
        return imapFolderPushV1(rows, limit).also { check(it >= 0) } != 0
    }

    fun pushRetry(reason: Int): Long {
        MailNativeLibrary.load()
        return imapRetryV1(reason)
    }

    fun copyReceipt(atoms: Array<String>, facts: LongArray, bound: Boolean): LongArray? {
        MailNativeLibrary.load()
        return imapReceiptV2(atoms, facts, bound)
    }

    class AssignmentPlan(private val bits: Int) {
        // Phase 3 was added to an existing JNI entry point. Reject an old or
        // unknown native plan before any flag or transfer side effect.
        init { check(bits == 0x432 || bits == 0x531 || bits == 0x1532) { "Invalid IMAP assignment plan" } }
        val markSource get() = bits and 0x1000 != 0
        val omitted get() = bits and 15
        fun received(complete: Boolean) = (bits ushr (if (complete) 8 else 4)) and 15
    }

    fun assignmentPlan(mark: Boolean, plus: Boolean) = AssignmentPlan(transferEffect(3, mark, plus))

    fun searchMessageId(id: String) = search(id, 2, 0, 0)

    fun searchMailbox(query: String?, fullText: Boolean, required: Set<Flag>?, forbidden: Set<Flag>?) =
        search(query, if (fullText) 1 else 0, pack(required), pack(forbidden))

    private fun search(query: String?, mode: Int, required: Int, forbidden: Int): String {
        MailNativeLibrary.load()
        return imapSearchV1(query, mode, required, forbidden) ?: throw MessagingException("Invalid IMAP search")
    }

    private external fun imapFieldsV1(mode: Int, bits: Int, option: Int): String?

    private fun fields(mode: Int, bits: Int, option: Int): String {
        MailNativeLibrary.load()
        return imapFieldsV1(mode, bits, option) ?: throw MessagingException("Invalid IMAP fields")
    }

    private external fun imapFetchExchangePlansV1(): ByteArray

    internal fun fetchExchangePlans(): ByteArray {
        MailNativeLibrary.load()
        return imapFetchExchangePlansV1()
    }

    private external fun imapFetchV1(op: Int, a: Int, b: Int, head: String?, detail: String?): Int

    fun fetchStep(op: Int, a: Int, b: Int = 0, head: String? = null, detail: String? = null): Int {
        MailNativeLibrary.load()
        return imapFetchV1(op, a, b, head, detail).also { check(it >= 0) { "Invalid IMAP FETCH state" } }
    }

    class FetchRequest(val fields: String, plan: Int) {
        val window = plan ushr 8
        val stream = plan and 1 != 0
        val partial = plan and 2 != 0
    }

    fun fetchRequest(profile: FetchProfile, maximum: Int): FetchRequest {
        var bits = 0
        for (item in profile) bits = bits or when (item ?: continue) {
            FetchProfile.Item.FLAGS -> 1
            FetchProfile.Item.ENVELOPE -> 2
            FetchProfile.Item.STRUCTURE -> 4
            FetchProfile.Item.BODY_SANE -> 8
            FetchProfile.Item.BODY -> 16
        }
        return FetchRequest(fields(0, bits, maximum), fetchStep(Receive.REQUEST, bits, maximum))
    }

    private val flagOrder = arrayOf(Flag.DELETED, Flag.SEEN, Flag.ANSWERED, Flag.FLAGGED, Flag.DRAFT, Flag.FORWARDED)
    private fun decodeFlag(token: String, permanent: Boolean) =
        flagOrder.getOrNull(fetchStep(Receive.FLAG, if (permanent) 1 else 0, head = token) - 1)

    // Only cache the fixed native vocabulary, never server-provided strings.
    // Conventional spellings avoid a JNI crossing on every message.
    private val standardFlags by lazy {
        fields(6, 0, 0).split(' ').associateWith { decodeFlag(it, false) to decodeFlag(it, true) }
    }

    fun readFlag(token: String, permanent: Boolean = false): Flag? {
        if (token.length > 16) return null
        val pair = standardFlags[token] ?: return decodeFlag(token, permanent)
        return if (permanent) pair.second else pair.first
    }

    fun writeFlags(flags: Iterable<Flag>, forwarded: Boolean, add: Boolean? = null, all: Boolean = false): String {
        val mode = if (add == null) 1 else (if (all) 4 else 2) + (if (add) 0 else 1)
        return fields(mode, pack(flags, writing = true), if (forwarded) 1 else 0)
    }

    private fun pack(flags: Iterable<Flag>?, writing: Boolean = false): Int {
        var bits = 0
        var shift = 0
        for (flag in flags ?: return 0) {
            val code = when (flag) {
                Flag.DELETED -> 1
                Flag.SEEN -> 2
                Flag.ANSWERED -> 3
                Flag.FLAGGED -> 4
                Flag.DRAFT -> 5
                Flag.RECENT -> 6
                Flag.FORWARDED -> if (writing) 7 else error("Unsupported flag: $flag")
                else -> if (writing) continue else error("Unsupported flag: $flag")
            }
            require(shift <= 27)
            bits = bits or (code shl shift)
            shift += 3
        }
        return bits
    }

    fun imapCommands(prefix: String, suffix: String, ids: Set<Long>, lengthLimit: () -> Int): List<String> {
        require(ids.isNotEmpty()) { "groupIds() must be called with non-empty set of IDs" }
        // The original grouper rejected these inputs before the capability lookup
        // could open a connection. Preserve that ordering at the transport boundary.
        require(ids.size != 2 || -1L !in ids || 0L !in ids) { "Must have at least one ID" }
        val ending = if (suffix.isEmpty()) "" else " $suffix"
        val budget = lengthLimit().toLong() - prefix.toByteArray().size - 1 - ending.toByteArray().size
        val plan = try {
            MailNativeLibrary.load()
            imapPlanV1(ids.toLongArray(), budget)
        } catch (error: UnsatisfiedLinkError) {
            throw MessagingException("IMAP command planner unavailable", error)
        } ?: throw MessagingException("IMAP command exceeds the maximum length for a single UID or range")

        return buildList {
            var start = 0
            while (start < plan.length) {
                val stop = plan.indexOf('\n', start).let { if (it < 0) plan.length else it }
                add(buildString {
                    append(prefix).append(' ').append(plan, start, stop).append(ending)
                })
                start = stop + 1
            }
        }
    }
}
