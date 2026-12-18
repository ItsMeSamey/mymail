package app.smallthings.email.legacy.mail.internet

import android.net.Uri
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.message.extractors.BasicPartInfo
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException
import java.util.regex.Pattern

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
