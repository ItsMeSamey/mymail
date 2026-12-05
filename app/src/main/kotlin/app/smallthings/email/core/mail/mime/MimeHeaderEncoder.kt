package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary

object MimeHeaderEncoder {
    @JvmStatic
    fun encode(name: String, value: String): String {
        MailNativeLibrary.load()
        return encodeHeader(name.length + 2, value)
    }

    @JvmStatic
    internal fun encodedWord(value: String): String {
        MailNativeLibrary.load()
        return encodeHeader(-1, value)
    }

    @JvmStatic private external fun encodeHeader(used: Int, value: String): String
}

/** Apache James mime4j encoded-word compatibility entry point. */
internal object EncoderUtil {
    @JvmStatic
    fun encodeEncodedWord(text: String?): String = MimeHeaderEncoder.encodedWord(requireNotNull(text))
}
