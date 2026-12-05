package app.smallthings.email.legacy

import app.smallthings.email.core.common.mail.MailboxNative

class EmailAddressValidator {
    fun isValidAddressOnly(text: CharSequence): Boolean {
        val input = text.toString()
        // Android and the host JVM use different Unicode tables for POSIX Graph and Blank.
        // A colon is legal only inside a quoted local part, including after an escape.
        val portableInput = if (input.startsWith('"') && input.any { it.code > 127 }) {
            platformQuotedCharacters.replace(input, ":")
        } else {
            input
        }
        return MailboxNative.validIdentity(portableInput)
    }

    private companion object {
        val platformQuotedCharacters = Regex("""[\p{Graph}\p{Blank}&&[^\x00-\x7f]]+""")
    }
}
