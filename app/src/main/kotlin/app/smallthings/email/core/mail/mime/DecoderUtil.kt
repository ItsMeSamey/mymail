package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.Message
import java.io.ByteArrayInputStream
import java.io.IOException
import org.apache.james.mime4j.codec.QuotedPrintableInputStream

/** Incoming RFC 2047 words, based on Apache James mime4j DecoderUtil. */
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

    @JvmStatic private fun unusualQuotedWord(text: String): ByteArray {
        val wire = text.replace("_", "=20").toByteArray(Charsets.US_ASCII)
        return QuotedPrintableInputStream(ByteArrayInputStream(wire)).use { stream ->
            try { stream.readBytes() } catch (_: IOException) { byteArrayOf() }
        }
    }
}
