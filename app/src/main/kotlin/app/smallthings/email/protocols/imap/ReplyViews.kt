package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.core.common.mail.Flag
import java.util.Collections
import java.util.EnumSet
import java.util.Locale

// Shape adapter for Rust imap::replies. Never cache a view of a mutable
// ImapList, and never flatten FETCH bodies or copy arbitrary reply text.
internal fun ImapList.replyView(tagged: Boolean = (this as? ImapResponse)?.isTagged == true): Int {
    val second = getOrNull(1)
    val code = second as? ImapList
    val third = getOrNull(2)
    return MailBackend.reply(
        firstOrNull() as? String, (code?.firstOrNull() ?: second) as? String, tagged, size, code?.size ?: -1,
        if (third == null) -1 else (third as? String)?.length ?: -2,
        (code?.getOrNull(1) as? String)?.toLongOrNull() ?: 0L,
    )
}

// Re-read mutable replies for each consumer. One bounded control batch,
// not a native call for every mailbox. Only shape bits and protocol words.
private fun List<ImapResponse>.controlWindow(base: Int, count: Int): String {
    val packet = buildString(count * 6) {
        for (i in base until base + count) {
            val row = this@controlWindow[i]
            val code = row.getOrNull(1) as? ImapList
            val third = row.getOrNull(2)
            val head = (row.firstOrNull() as? String)?.takeIf { it.length <= 10 }.orEmpty()
            val key = (code?.firstOrNull() as? String)?.takeIf { it.length <= 10 }.orEmpty()
            val children = code?.size?.coerceAtMost(2)?.plus(1) ?: 0
            val width = if (third == null) 1 else (third as? String)?.length?.coerceAtMost(2)?.plus(2) ?: 0
            append((head.length + key.length * 16 + (if (row.isTagged) 256 else 0) +
                (if (row.size >= 4) 512 else 0) + children * 1024 + width * 4096).toChar())
            append(head).append(key)
        }
    }
    return MailBackend.controls(packet, count)
}

internal inline fun List<ImapResponse>.controls(visit: (ImapResponse, Int) -> Unit) {
    for (base in indices step 32) {
        val count = minOf(32, size - base)
        val views = controlWindow(base, count)
        for (i in views.indices) visit(this[base + i], views[i].code)
    }
}

private fun ImapList.words(from: Int, enabled: Boolean = false): Set<String>? {
    val out: MutableSet<String> = if (enabled) linkedSetOf() else HashSet(size - from)
    for (i in from until size) out += (this[i] as? String ?: return null).uppercase(Locale.US)
    return if (enabled) out else Collections.unmodifiableSet(out)
}

internal class CapabilityResponse private constructor(val capabilities: Set<String>) {
    companion object {
        @JvmStatic fun parse(list: ImapList): CapabilityResponse? =
            if (list.replyView(false) and 255 == 3) list.words(1)?.let(::CapabilityResponse) else null
        @JvmStatic fun parse(rows: List<ImapResponse>): CapabilityResponse? {
            rows.controls { row, view ->
                when (view and 255) {
                    3 -> row.words(1)
                    5 -> row.getList(1).words(1)
                    else -> null
                }?.let { return CapabilityResponse(it) }
            }
            return null
        }
    }
}

internal class EnabledResponse private constructor(val capabilities: Set<String>) {
    companion object {
        fun parse(rows: List<ImapResponse>): EnabledResponse? {
            rows.controls { row, view ->
                if (view and 255 == 4) row.words(1, enabled = true)?.let { return EnabledResponse(it) }
            }
            return null
        }
    }
}

internal class NamespaceResponse private constructor(val prefix: String, val hierarchyDelimiter: String) {
    companion object {
        @JvmStatic fun parse(rows: List<ImapResponse>): NamespaceResponse? {
            rows.controls { row, view -> if (view and 255 == 2) from(row)?.let { return it } }
            return null
        }
        @JvmStatic fun parse(row: ImapResponse): NamespaceResponse? =
            if (row.replyView() and 255 == 2) from(row) else null
        private fun from(row: ImapResponse): NamespaceResponse? {
            val first = row.getList(1)[0] as? ImapList ?: return null
            return NamespaceResponse(first.getOrNull(0) as? String ?: return null, first.getOrNull(1) as? String ?: return null)
        }
    }
}

internal class PermanentFlagsResponse private constructor(val flags: Set<Flag>, private val keywords: Boolean) {
    fun canCreateKeywords() = keywords
    companion object {
        @JvmStatic fun parse(row: ImapResponse): PermanentFlagsResponse? =
            if (row.replyView() and 255 == 13) from(row) else null

        fun from(row: ImapResponse): PermanentFlagsResponse? {
            val source = row.getList(1)[1] as? ImapList ?: return null
            val flags = EnumSet.noneOf(Flag::class.java)
            for (entry in source) MailBackend.readFlag(entry as? String ?: return null, permanent = true)?.let { flags.add(it) }
            return PermanentFlagsResponse(Collections.unmodifiableSet(flags), "\\*" in source)
        }
    }
}

internal class SelectOrExamineResponse private constructor(private val mode: OpenMode?) {
    fun hasOpenMode() = mode != null
    val openMode get() = checkNotNull(mode) { "Called getOpenMode() despite hasOpenMode() returning false" }
    companion object {
        @JvmStatic fun parse(row: ImapResponse): SelectOrExamineResponse? {
            val view = row.replyView()
            if (!row.isTagged || view and 0x2000 == 0) return null
            return SelectOrExamineResponse(when (view and 255) {
                6 -> OpenMode.READ_ONLY
                7 -> OpenMode.READ_WRITE
                else -> null
            })
        }
    }
}

internal class UidValidityResponse private constructor(val uidValidity: Long) {
    companion object {
        @JvmStatic fun parse(row: ImapResponse): UidValidityResponse? =
            if (row.replyView() and 255 == 12) UidValidityResponse(row.getList(1).getLong(1)) else null
    }
}

internal object ResponseCodeExtractor {
    const val AUTHENTICATION_FAILED = "AUTHENTICATIONFAILED"
    @JvmStatic fun getResponseCode(row: ImapResponse): String? =
        if (row.replyView() and 0x100 != 0) row.getList(1).getString(0) else null
}

internal object ResponseTextExtractor {
    fun getResponseText(row: ImapResponse): String? = row.getOrNull(row.replyView() ushr 16) as? String
}

internal object AlertResponse {
    @JvmStatic fun getAlertText(row: ImapResponse): String? =
        if (row.replyView() and 0x200 != 0) row.getString(2) else null
}

internal class ListResponse private constructor(
    val attributes: List<String>, val hierarchyDelimiter: String?, val name: String,
) {
    companion object {
        fun fromPimalaya(fields: Array<String>): List<ListResponse> {
            require(fields.size % 3 == 0)
            return List(fields.size / 3) { index ->
                val start = index * 3
                val attributes = fields[start + 2].split(' ').filter(String::isNotEmpty)
                ListResponse(attributes, fields[start + 1].ifEmpty { null }, fields[start])
            }
        }

        @JvmStatic fun parseList(rows: List<ImapResponse>) = parse(rows, false, false)
        @JvmStatic fun parseLsub(rows: List<ImapResponse>) = parse(rows, true, false)

        fun parse(rows: List<ImapResponse>, subscribed: Boolean, strict: Boolean): List<ListResponse> {
            val requested = if (subscribed) 0x1000 else 0x800
            return buildList {
                rows.controls { row, view ->
                    if (view and requested == 0) return@controls
                    val attrs = if (view and 255 == 1) row.getList(1) else null
                    if (attrs == null || attrs.any { it !is String } || !row.isString(3)) {
                        if (strict) throw app.smallthings.email.core.common.exception.MessagingException("Incomplete folder listing")
                        return@controls
                    }
                    @Suppress("UNCHECKED_CAST")
                    add(ListResponse(Collections.unmodifiableList(ArrayList(attrs) as List<String>), row.getString(2), row.getString(3)))
                }
            }
        }
    }
}
