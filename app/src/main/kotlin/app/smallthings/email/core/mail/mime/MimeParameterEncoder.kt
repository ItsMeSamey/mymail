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
