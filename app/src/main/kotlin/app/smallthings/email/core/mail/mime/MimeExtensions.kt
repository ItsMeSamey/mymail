package app.smallthings.email.legacy.mail.internet

import android.net.Uri
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeHeader.Field.NameValueField
import app.smallthings.email.legacy.mail.internet.MimeHeader.Field.RawField
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.message.extractors.BasicPartInfo
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException
import java.util.ArrayList
import java.util.LinkedHashSet
import java.util.UUID
import java.util.regex.Pattern

// RFC 5322, section 2.1.1
internal const val RECOMMENDED_MAX_LINE_LENGTH = 78

// RFC 5234: CRLF = %d13.10
internal const val CRLF = "\r\n"

/**
 * Encode and fold email addresses for use in header values.
 */
object AddressHeaderBuilder {
    @JvmStatic
    fun createHeaderValue(addresses: Array<Address>): String {
        require(addresses.isNotEmpty()) { "addresses must not be empty" }

        return buildString {
            var lineLength = 0
            for ((index, address) in addresses.withIndex()) {
                val encodedAddress = address.toEncodedString()
                val encodedAddressLength = encodedAddress.length

                if (index > 0 && lineLength + 2 + encodedAddressLength + 1 > RECOMMENDED_MAX_LINE_LENGTH) {
                    append(",$CRLF ")
                    append(encodedAddress)
                    lineLength = encodedAddressLength + 1
                } else {
                    if (index > 0) {
                        append(", ")
                        lineLength += 2
                    }

                    append(encodedAddress)
                    lineLength += encodedAddressLength
                }
            }
        }
    }
}

/** MailCraft decodes RFC 2047 text. Carrier-specific mappings retain Android message context. */
internal object DecoderUtil {
    @JvmStatic
    fun decodeEncodedWords(body: String, message: Message?): String {
        if (!body.contains("=?")) return body
        MailNativeLibrary.load()
        return decodeWords(body, message)
    }

    @JvmStatic private external fun decodeWords(body: String, message: Message?): String

    @JvmStatic private fun fixCharset(name: String, message: Message?): String? = try {
        CharsetSupport.fixupCharset(name, message)
    } catch (_: MessagingException) {
        null
    }

    @JvmStatic private fun platformText(name: String, data: ByteArray): String = try {
        CharsetSupport.decodeWordBytes(data, name)
    } catch (_: IOException) {
        "null" // StringBuilder.append(null) in the original reader.
    }
}

/**
 * Decodes text encoded as `text/plain; format=flowed` (RFC 3676).
 */
object FlowedMessageUtils {
    private const val QUOTE = '>'
    private const val SPACE = ' '
    private const val CR = '\r'
    private const val LF = '\n'

    /** Decode the actual part header; a missing or inapplicable format leaves the text untouched. */
    @JvmStatic
    fun deflow(text: String, contentType: String?): String {
        val mode = contentType?.let(MimeParameterDecoder::readerMode) ?: return text
        if (mode < 0) return text

        if (text.isEmpty()) return text
        if (text.first() != QUOTE && text.first() != SPACE &&
            text.last() != SPACE && text.last() != CR && text.indexOf(LF) < 0
        ) {
            return text
        }

        return reconstruct(text, mode != 0)
    }

    @JvmStatic private external fun reconstruct(text: String, delSp: Boolean): String
}

object Headers {
    @JvmStatic
    fun contentType(mimeType: String, name: String): String {
        return MimeParameterEncoder.encode(mimeType, mapOf("name" to name))
    }

    @JvmStatic
    fun contentType(mimeType: String, charset: String, name: String?): String {
        val parameters = if (name == null) {
            mapOf("charset" to charset)
        } else {
            mapOf("charset" to charset, "name" to name)
        }

        return MimeParameterEncoder.encode(mimeType, parameters)
    }

    @JvmStatic
    fun contentTypeForMultipart(mimeType: String, boundary: String): String {
        return MimeParameterEncoder.encode(mimeType, mapOf("boundary" to boundary))
    }

    @JvmStatic
    @JvmOverloads
    fun contentDisposition(disposition: String, fileName: String, size: Long? = null): String {
        val parameters = if (size == null) {
            mapOf("filename" to fileName)
        } else {
            mapOf("filename" to fileName, "size" to size.toString())
        }

        return MimeParameterEncoder.encode(disposition, parameters)
    }
}

class MessageIdGenerator(private val uuidGenerator: UuidGenerator) {
    fun generateMessageId(message: Message): String {
        val uuid = uuidGenerator.randomUuid()
        val hostname = message.from.firstHostname ?: message.replyTo.firstHostname ?: "email.invalid"

        return "<$uuid@$hostname>"
    }

    private val Array<Address>?.firstHostname: String?
        get() = this?.firstOrNull()?.hostname

    companion object {
        @JvmStatic
        fun getInstance(): MessageIdGenerator = MessageIdGenerator(LegacyMailUuidGenerator())
    }
}

interface UuidGenerator {
    fun randomUuid(): String
}

class LegacyMailUuidGenerator : UuidGenerator {
    override fun randomUuid(): String {
        // We use upper case here to match Apple Mail Message-ID format (for privacy)
        return UUID.randomUUID().toString().uppercase()
    }
}

class MimeHeader {
    private val fields: MutableList<Field> = ArrayList()

    val headerNames: Set<String>
        get() = fields.mapTo(LinkedHashSet()) { it.name }

    val headers: List<Header>
        get() = fields.map { Header(it.name, it.value) }

    var checkHeaders = false

    fun clear() {
        fields.clear()
    }

    fun getFirstHeader(name: String): String? {
        return fields.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
    }

    fun addHeader(name: String, value: String) {
        requireValidHeader(name, value)
        val field = NameValueField(name, value)
        fields.add(field)
    }

    fun addRawHeader(name: String, raw: String) {
        requireValidRawHeader(name, raw)
        val field = RawField(name, raw)
        fields.add(field)
    }

    fun setHeader(name: String, value: String) {
        removeHeader(name)
        addHeader(name, value)
    }

    fun getHeader(name: String): Array<String> {
        return fields.asSequence()
            .filter { field -> field.name.equals(name, ignoreCase = true) }
            .map { field -> field.value }
            .toList()
            .toTypedArray()
    }

    fun removeHeader(name: String) {
        fields.removeAll { field -> field.name.equals(name, ignoreCase = true) }
    }

    override fun toString(): String {
        return buildString {
            appendFields()
        }
    }

    @Throws(IOException::class)
    @JvmOverloads
    fun writeTo(out: OutputStream, terminate: Boolean = false) {
        val writer = out.writer().buffered(1024)
        writer.appendFields()
        if (terminate) writer.append(CRLF)
        writer.flush()
    }

    private fun Appendable.appendFields() {
        for (field in fields) {
            when (field) {
                is RawField -> append(field.raw)
                is NameValueField -> appendNameValueField(field)
            }
            append(CRLF)
        }
    }

    private fun Appendable.appendNameValueField(field: Field) {
        append(field.name)
        append(": ")
        append(field.value)
    }

    private fun requireValidHeader(name: String, value: String) {
        if (checkHeaders) {
            checkHeader(name, value)
        }
    }

    private fun requireValidRawHeader(name: String, raw: String) {
        if (checkHeaders) {
            if (!raw.startsWith(name)) throw AssertionError("Raw header value needs to start with header name")
            val delimiterIndex = raw.indexOf(':')
            val value = if (delimiterIndex == raw.lastIndex) "" else raw.substring(delimiterIndex + 1).trimStart()

            checkHeader(name, value)
        }
    }

    private fun checkHeader(name: String, value: String) {
        try {
            MimeHeaderChecker.checkHeader(name, value)
        } catch (e: MimeHeaderParserException) {
            // Use AssertionError so we crash the app
            throw AssertionError("Invalid header", e)
        }
    }

    companion object {
        const val SUBJECT = "Subject"
        const val HEADER_CONTENT_TYPE = "Content-Type"
        const val HEADER_CONTENT_TRANSFER_ENCODING = "Content-Transfer-Encoding"
        const val HEADER_CONTENT_DISPOSITION = "Content-Disposition"
        const val HEADER_CONTENT_ID = "Content-ID"
        const val HEADER_DISPOSITION_NOTIFICATION_TO = "Disposition-Notification-To"
        const val HEADER_X_CONFIRM_READING_TO = "X-Confirm-Reading-To"
        const val HEADER_RETURN_RECEIPT_TO = "Return-Receipt-To"
    }

    private sealed class Field(val name: String) {
        abstract val value: String

        class NameValueField(name: String, override val value: String) : Field(name) {
            override fun toString(): String {
                return "$name: $value"
            }
        }

        class RawField(name: String, val raw: String) : Field(name) {
            override val value: String
                get() {
                    val delimiterIndex = raw.indexOf(':')
                    return if (delimiterIndex == raw.lastIndex) {
                        ""
                    } else {
                        raw.substring(delimiterIndex + 1).trim()
                    }
                }

            override fun toString(): String {
                return raw
            }
        }
    }
}

object MimeHeaderEncoder {
    @JvmStatic
    fun encode(name: String, value: String): String {
        MailNativeLibrary.load()
        return encodeHeader(name.length + 2, value)
    }

    @JvmStatic private external fun encodeHeader(used: Int, value: String): String
}

class MimeHeaderParserException(message: String, val errorIndex: Int = -1) : RuntimeException(message)

/** The native parser owns RFC 2045/2231 syntax, ordering and continuation reconstruction. */
object MimeParameterDecoder {
    @JvmStatic
    fun decode(headerBody: String): MimeValue {
        MailNativeLibrary.load()
        return parameters(headerBody)
    }

    fun basicCharset(headerBody: String): String? {
        MailNativeLibrary.load()
        return charset(headerBody)
    }

    @JvmStatic
    fun extractHeaderValue(headerBody: String): String {
        MailNativeLibrary.load()
        return parse(headerBody)
    }

    @JvmStatic
    fun excludesTextBody(disposition: String): Boolean {
        MailNativeLibrary.load()
        return excludes(disposition)
    }

    internal fun attachmentName(part: Part, display: Boolean): String? {
        val raw = part.disposition
        MailNativeLibrary.load()
        return partName(part, raw, display)
    }

    internal fun attachmentBasic(part: Part): BasicPartInfo {
        val raw = part.disposition
        MailNativeLibrary.load()
        return partBasic(part, raw)
    }

    @JvmStatic
    fun attachmentView(part: Part, uri: Uri, stored: Long, available: Boolean, unavailable: Boolean): AttachmentViewInfo {
        val mime = part.mimeType
        val raw = part.disposition
        MailNativeLibrary.load()
        return partView(part, raw, mime, uri, stored, available, unavailable)
    }

    @JvmStatic private external fun partName(part: Part, raw: String?, display: Boolean): String?
    @JvmStatic private external fun partBasic(part: Part, raw: String?): BasicPartInfo
    @JvmStatic private external fun partView(
        part: Part, raw: String?, mime: String?, uri: Uri, stored: Long, available: Boolean, unavailable: Boolean,
    ): AttachmentViewInfo

    // Only the actual platform getters, catalog, text engine and JVM record constructors.
    @JvmStatic private fun partContentType(part: Part): String? = part.contentType
    @JvmStatic private fun partMime(part: Part): String? = part.mimeType
    @JvmStatic private fun partExtension(mime: String): String? = MimeTypeUtil.getExtensionByMimeType(mime)
    @JvmStatic private fun partMatches(text: String, pattern: String): Boolean = Pattern.matches(pattern, text)
    @JvmStatic private fun partHasCid(part: Part): Boolean = part.getHeader(MimeHeader.HEADER_CONTENT_ID).isNotEmpty()
    @JvmStatic private fun makeBasic(name: String, size: Long, present: Boolean) =
        BasicPartInfo(name, if (present) size else null)
    @JvmStatic private fun makeView(
        mime: String?, name: String, size: Long, uri: Uri, inline: Boolean, part: Part, available: Boolean, unavailable: Boolean,
    ) = AttachmentViewInfo(mime, name, size, uri, inline, part, available, unavailable)

    @JvmStatic private external fun parse(header: String): String
    @JvmStatic private external fun parameters(header: String): MimeValue
    @JvmStatic private external fun charset(header: String): String?
    @JvmStatic internal fun readerMode(header: String): Int {
        MailNativeLibrary.load()
        return flowedMode(header)
    }
    @JvmStatic private external fun flowedMode(header: String): Int
    @JvmStatic private fun lowercase(value: String): String = value.lowercase()
    @JvmStatic private external fun excludes(header: String): Boolean

    @JvmStatic private fun supportsCharset(name: String): Boolean =
        try { Charset.isSupported(name) } catch (_: IllegalCharsetNameException) { false }

    @JvmStatic private fun decodeRun(name: String, bytes: ByteArray): String = String(bytes, Charset.forName(name))

    @JvmStatic private fun decodeWord(text: String): String = DecoderUtil.decodeEncodedWords(text, null)

    @JvmStatic private fun fail(message: String, index: Int) {
        throw MimeHeaderParserException(message, index)
    }

    // Only construct existing JVM collection types. No wire grammar, parameter
    // selection, charset grouping or parse-error recovery lives in this adapter.
    @JvmStatic private fun project(value: String, pairs: Array<String>?, end: Int, at: Int): MimeValue {
        val errorIndex = at.takeIf { it >= 0 }
        if (pairs == null) return MimeValue(value, parserErrorIndex = errorIndex)
        val parameters = linkedMapOf<String, String>()
        for (i in 0 until end step 2) parameters[pairs[i]] = pairs[i + 1]
        val ignored = List((pairs.size - end) / 2) { i ->
            val offset = end + 2 * i
            pairs[offset] to pairs[offset + 1]
        }
        return MimeValue(value, parameters, ignored, errorIndex)
    }
}

/** Encode MIME parameter values as specified in RFC 2045 and RFC 2231. */
object MimeParameterEncoder {
    @JvmStatic
    fun encode(value: String, parameters: Map<String, String>): String {
        if (parameters.isEmpty()) return value
        MailNativeLibrary.load()
        val fields = buildString {
            appendField(value)
            for ((name, parameter) in parameters) {
                appendField(name)
                appendField(parameter)
            }
        }
        return formatFields(fields, false)
    }

    private fun StringBuilder.appendField(field: String) {
        append((field.length ushr 16).toChar())
        append(field.length.toChar())
        append(field)
    }

    // The IMAP host supplies the incoming ordered pairs, including duplicates.
    // Only disposition parameter names used platform lowercase in this path.
    internal fun bodyStructure(base: String, pairs: List<*>?, lowerNames: Boolean): String {
        if (pairs.isNullOrEmpty()) return base
        val fields = buildString {
            appendField(base)
            for (i in pairs.indices step 2) {
                val name = pairs[i] as String?
                appendField(if (lowerNames) name!!.lowercase() else name.toString())
                appendField(pairs[i + 1] as String)
            }
        }
        MailNativeLibrary.load()
        return formatFields(fields, true)
    }

    @JvmStatic private external fun formatFields(fields: String, bodyStructure: Boolean): String
}

data class MimeValue(
    val value: String,
    val parameters: Map<String, String> = emptyMap(),
    val ignoredParameters: List<Pair<String, String>> = emptyList(),
    val parserErrorIndex: Int? = null,
)
