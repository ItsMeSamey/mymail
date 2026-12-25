package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.mail.Address

/**
 * Used to parse name & email address pairs entered by the user.
 *
 * TODO: Build a custom implementation that can deal with typical inputs from users who are not familiar with the
 *  RFC 5322 address-list syntax. See (ignored) tests in `UserInputEmailAddressParserTest`.
 */
internal object UserInputEmailAddressParser {

    @JvmStatic
    @Throws(NonAsciiEmailAddressException::class)
    fun parse(input: String): List<Address> = Address.editorCandidates(input).mapNotNull { row ->
        if (row is String) throw NonAsciiEmailAddressException(row)
        Address.parse((row as Address).toEncodedString()).firstOrNull()
    }
}

internal class NonAsciiEmailAddressException(message: String) : Exception(message)
