package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary

object MimeHeaderEncoder {
    @JvmStatic
    fun encode(name: String, value: String): String {
        MailNativeLibrary.load()
        return encodeHeader(name.length + 2, value)
    }

    @JvmStatic private external fun encodeHeader(used: Int, value: String): String
}
