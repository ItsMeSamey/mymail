package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.Message
import java.io.IOException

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
