package app.smallthings.email.legacy.mail.internet

/**
 * Check unstructured header field syntax.
 *
 * This does not allow the obsolete syntax. Only use this for messages constructed by Email, not incoming messages.
 *
 * See RFC 5322
 * ```
 * optional-field =  field-name ":" unstructured CRLF
 * field-name     =  1*ftext
 * ftext          =  %d33-57 / %d59-126  ; Printable US-ASCII characters not including ":".
 *
 * unstructured   =  (*([FWS] VCHAR) *WSP) / obs-unstruct
 * FWS            =  ([*WSP CRLF] 1*WSP) / obs-FWS  ; Folding white space
 * ```
 */
object MimeHeaderChecker {
    fun checkHeader(name: String, value: String) {
        app.smallthings.email.backend.MailNativeLibrary.load()
        val status = validate(name, value)
        if (status == 0L) return
        val index = status.toInt()
        val message = when ((status ushr 32).toInt()) {
            1 -> throw MimeHeaderParserException("Header name contains characters not allowed: $name")
            2 -> "Line exceeds 998 characters"
            3 -> "Unexpected character (${value[index].code})"
            4 -> "Expected LF"
            5 -> "Expected WSP"
            6 -> "Expected VCHAR"
            else -> error("Invalid header check result")
        }
        throw MimeHeaderParserException(message, index)
    }

    @JvmStatic private external fun validate(name: String, value: String): Long
}
