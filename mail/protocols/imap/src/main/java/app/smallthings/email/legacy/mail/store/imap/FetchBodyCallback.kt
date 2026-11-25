package app.smallthings.email.legacy.mail.store.imap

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
    private class Origin(val token: String)
    private class BodyString(val value: String)

    // Bare NIL and a partial origin are syntax. The same characters in quoted strings are body bytes.
    fun decodeBodyAtom(list: ImapList, token: String): Any {
        val body = lastBody(list)
        if (body < 0 || bodyValueIndex(list, body) != list.size) return token
        return when {
            token.equals("NIL", ignoreCase = true) -> Unavailable
            token.startsWith('<') && token.endsWith('>') && token.substring(1, token.lastIndex).toLongOrNull() != null -> Origin(token)
            else -> throw IOException("Invalid IMAP BODY value")
        }
    }

    fun decodeBodyString(list: ImapList, value: String): Any {
        val body = lastBody(list)
        return if (body >= 0 && bodyValueIndex(list, body) == list.size) BodyString(value) else value
    }

    override fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any? {
        val list = response.getKeyedValue("FETCH") as? ImapList ?: return null
        val body = lastBody(list)
        if (body < 0 || bodyValueIndex(list, body) != list.size) return null
        val uid = list.getKeyedValue("UID") as? String
        if (!matchesSection(list, body) || (uid != null && uid !in uids)) {
            literal.skipRemaining()
            return Unavailable
        }
        if (uid != null) return decodeCandidate(literal)

        // Preserve octets with bounded memory when UID follows a large literal.
        val file = File.createTempFile("imap-fetch", null, BinaryTempFileBody.getTempDirectory())
        deferred.add(file)
        file.outputStream().use { literal.copyTo(it) }
        return file
    }

    fun bodyFor(list: ImapList, uid: String): Candidate? {
        if (uid !in uids) return null
        val body = list.indices.lastOrNull { isBody(list, it) && matchesSection(list, it) } ?: return null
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

    private fun lastBody(list: ImapList): Int = list.indices.lastOrNull { isBody(list, it) } ?: -1

    private fun matchesSection(list: ImapList, body: Int): Boolean {
        val fields = list[body + 1] as ImapList
        val matches = if (section.isEmpty()) {
            fields.isEmpty()
        } else {
            fields.size == 1 && section.equals(fields[0] as? String, ignoreCase = true)
        }
        val origin = list.getOrNull(body + 2) as? Origin
        return matches && (origin == null || allowPartial && origin.token == "<0>")
    }

    private fun bodyValueIndex(list: ImapList, body: Int): Int =
        if (list.getOrNull(body + 2) is Origin) body + 3 else body + 2

    override fun close() {
        finishResponse()
        unclaimed.forEach { it.delete() }
        unclaimed.clear()
    }
}
