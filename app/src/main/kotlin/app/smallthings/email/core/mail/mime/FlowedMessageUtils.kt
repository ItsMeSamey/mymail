package app.smallthings.email.legacy.mail.internet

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
