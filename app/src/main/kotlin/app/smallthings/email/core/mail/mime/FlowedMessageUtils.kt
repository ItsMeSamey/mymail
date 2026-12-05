package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary

/**
 * Decodes text encoded as `text/plain; format=flowed` (RFC 3676).
 */
object FlowedMessageUtils {
    private const val QUOTE = '>'
    private const val SPACE = ' '
    private const val CR = '\r'
    private const val LF = '\n'

    @JvmStatic
    fun deflow(text: String, delSp: Boolean): String {
        if (text.isEmpty()) return text
        if (text.first() != QUOTE && text.first() != SPACE &&
            text.last() != SPACE && text.last() != CR && text.indexOf(LF) < 0
        ) {
            return text
        }

        MailNativeLibrary.load()
        return reconstruct(text, delSp)
    }

    @JvmStatic private external fun reconstruct(text: String, delSp: Boolean): String
}
