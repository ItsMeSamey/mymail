package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary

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
        return encodeFields(fields)
    }

    private fun StringBuilder.appendField(field: String) {
        append((field.length ushr 16).toChar())
        append(field.length.toChar())
        append(field)
    }

    @JvmStatic private external fun encodeFields(fields: String): String

    fun String.isToken() = when {
        isEmpty() -> false
        else -> all { it.isTokenChar() }
    }

    // RFC 6532-style header values
    // Right now we only create such values for internal use (see IMAP BODYSTRUCTURE response parsing code)
    fun String.quotedUtf8(): String {
        return buildString(capacity = length + 16) {
            append(DQUOTE)
            for (c in this@quotedUtf8) {
                if (c == DQUOTE || c == BACKSLASH) {
                    append('\\').append(c)
                } else {
                    append(c)
                }
            }
            append(DQUOTE)
        }
    }
}
