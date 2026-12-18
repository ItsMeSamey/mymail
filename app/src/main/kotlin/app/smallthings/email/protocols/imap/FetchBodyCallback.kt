package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.ImapFetchExchange
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.IOException

/** Associates streamed BODY data with its UID and section regardless of FETCH attribute order. */
internal class FetchBodyCallback(
    private val uids: Set<String>,
    private val section: String,
    private val allowPartial: Boolean,
    private val bodyFactory: BodyFactory,
    private val decode: (InputStream, BodyFactory) -> Any,
) : ImapResponseCallback, Closeable {
    class Candidate(val value: Any, val files: List<File>)

    private val deferred = mutableListOf<File>()
    private val unclaimed = mutableSetOf<File>()
    private object Unavailable
    private enum class Origin { ZERO, OTHER }
    private class BodyString(val value: String)

    // Bare NIL and a partial origin are syntax. The same characters in quoted strings are body bytes.
    fun decodeBodyAtom(list: ImapList, token: String): Any {
        if (pendingBody(list) < 0) return token
        return when (MailBackend.fetchStep(Receive.ATOM, 0, head = token)) {
            1 -> Unavailable
            2 -> Origin.ZERO
            3 -> Origin.OTHER
            else -> throw IOException("Invalid IMAP BODY value")
        }
    }

    fun decodeBodyString(list: ImapList, value: String): Any =
        if (pendingBody(list) >= 0) BodyString(value) else value

    override fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any? {
        val list = response.getKeyedValue("FETCH") as? ImapList ?: return null
        val body = pendingBody(list)
        if (body < 0) return null
        val uid = list.getKeyedValue("UID") as? String
        when (route(list, body, uid)) {
            0 -> { literal.skipRemaining(); return Unavailable }
            2 -> return decodeCandidate(literal)
            1 -> Unit
            else -> throw IOException("Invalid IMAP literal action")
        }

        // Preserve octets with bounded memory when UID follows a large literal.
        val file = File.createTempFile("imap-fetch", null, BinaryTempFileBody.getTempDirectory())
        deferred.add(file)
        file.outputStream().use { literal.copyTo(it) }
        return file
    }

    fun bodyFor(list: ImapList, uid: String): Candidate? {
        if (uid !in uids) return null
        val body = list.indices.lastOrNull { isBody(list, it) && route(list, it, uid) == 2 } ?: return null
        return when (val value = list.getOrNull(bodyValueIndex(list, body))) {
            null, Unavailable -> null
            is BodyString -> value.value.byteInputStream().use(::decodeCandidate)
            is File -> value.inputStream().use(::decodeCandidate)
            is Candidate -> value
            else -> null
        }
    }

    private fun decodeCandidate(input: InputStream): Candidate {
        val files = mutableListOf<File>()
        val trackingFactory = BodyFactory { encoding, type, stream ->
            bodyFactory.createBody(encoding, type, stream).also { body ->
                if (body is BinaryTempFileBody) {
                    files.add(body.file)
                    unclaimed.add(body.file)
                }
            }
        }
        return Candidate(decode(input, trackingFactory), files)
    }

    fun adopt(candidate: Candidate) {
        candidate.files.forEach { unclaimed.remove(it) }
    }

    fun finishResponse() {
        deferred.forEach { it.delete() }
        deferred.clear()
    }

    private fun isBody(list: ImapList, at: Int): Boolean =
        ImapResponseParser.equalsIgnoreCase(list[at], "BODY") && list.getOrNull(at + 1) is ImapList

    // A pending value can only follow BODY + section [+ origin]. Never scan
    // the growing response for every new atom or quoted token.
    private fun pendingBody(list: ImapList): Int {
        val at = list.size - if (list.lastOrNull() is Origin) 3 else 2
        return if (at >= 0 && isBody(list, at)) at else -1
    }

    private fun route(list: ImapList, body: Int, uid: String?): Int {
        val fields = list[body + 1] as ImapList
        val matches = if (section.isEmpty()) fields.isEmpty()
            else fields.size == 1 && section.equals(fields[0] as? String, ignoreCase = true)
        val origin = list.getOrNull(body + 2) as? Origin
        val facts = (if (matches) 1 else 0) or (if (origin != null) 2 else 0) or
            (if (origin == Origin.ZERO) 4 else 0) or (if (allowPartial) 8 else 0)
        return ImapFetchExchange.literal(facts, if (uid == null) 0 else if (uid in uids) 1 else 2)
    }

    private fun bodyValueIndex(list: ImapList, body: Int): Int =
        if (list.getOrNull(body + 2) is Origin) body + 3 else body + 2

    override fun close() {
        finishResponse()
        unclaimed.forEach { it.delete() }
        unclaimed.clear()
    }
}
