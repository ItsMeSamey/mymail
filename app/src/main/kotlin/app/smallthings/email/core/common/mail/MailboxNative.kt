package app.smallthings.email.core.common.mail

import app.smallthings.email.backend.MailNativeLibrary

internal class LocalEncoding(val text: String, val warnings: Set<EmailAddress.Warning>)

internal enum class AccountMailboxResult { Valid, Blank, NotAllowed, InvalidOrUnsupported, Invalid }
internal enum class RecipientMailboxResult { Accept, Skip, NonAscii }

internal object MailboxNative {
    init { MailNativeLibrary.load() }

    private const val LONG_LOCAL = 1
    private const val LONG_ADDRESS = 2
    private const val EMPTY_LOCAL = 4
    private const val NEEDS_QUOTES = 8
    private const val LAST_SYNTAX_ERROR = 17

    fun parse(input: String, flags: Int): EmailAddress {
        val quoted = input.startsWith('"')
        if (quoted && '\\' in input) return parseEscaped(input, flags)
        return parseUnescaped(input, flags, quoted) { code, position -> fail(input, code, position) }
    }

    @Suppress("SwallowedException")
    fun parseOrNull(input: String): EmailAddress? {
        val flags = EmailAddressParserConfig.RELAXED.nativeFlags
        val quoted = input.startsWith('"')
        if (quoted && '\\' in input) {
            // The callback returns decoded text and reports syntax errors as exceptions.
            return try {
                parseEscaped(input, flags)
            } catch (_: EmailAddressParserException) {
                null
            }
        }
        return parseUnescaped(input, flags, quoted) { code, position ->
            if (code in 1..LAST_SYNTAX_ERROR) return null
            fail(input, code, position)
        }
    }

    private inline fun parseUnescaped(
        input: String,
        flags: Int,
        quoted: Boolean,
        onError: (Int, Int) -> Unit,
    ): EmailAddress {
        val result = scan(input, flags)
        val position = result.toInt()
        val code = (result ushr 32).toInt() and Int.MAX_VALUE
        if (result < 0) onError(code, position)
        val local = if (quoted) input.substring(1, position - 1) else input.substring(0, position)
        val encoded = if (code and NEEDS_QUOTES != 0) input.substring(0, position) else local
        return parsed(local, input.substring(position + 1), encoded, code)
    }

    @JvmStatic private external fun scan(input: String, flags: Int): Long
    @JvmStatic private external fun parseEscaped(input: String, flags: Int): EmailAddress
    @JvmStatic external fun format(local: String, domainLength: Int): LocalEncoding
    @JvmStatic external fun checkDomain(input: String)
    @JvmStatic external fun validIdentity(input: String): Boolean
    @JvmStatic private external fun account(input: String): Int
    @JvmStatic private external fun recipient(input: String): Int

    fun validateAccount(input: String): AccountMailboxResult = when (account(input)) {
        0 -> AccountMailboxResult.Valid
        1 -> AccountMailboxResult.Blank
        2 -> AccountMailboxResult.NotAllowed
        3 -> AccountMailboxResult.InvalidOrUnsupported
        4 -> AccountMailboxResult.Invalid
        else -> error("Unknown account mailbox result")
    }

    fun validateRecipient(input: String): RecipientMailboxResult = when (recipient(input)) {
        0 -> RecipientMailboxResult.Accept
        1 -> RecipientMailboxResult.Skip
        2 -> RecipientMailboxResult.NonAscii
        else -> error("Unknown recipient mailbox result")
    }

    @JvmStatic private fun encoding(encoded: String, flags: Int): LocalEncoding {
        val warnings = if (flags == 0) emptySet() else buildSet {
            if (flags and LONG_LOCAL != 0) add(EmailAddress.Warning.LocalPartExceedsLengthLimit)
            if (flags and LONG_ADDRESS != 0) add(EmailAddress.Warning.EmailAddressExceedsLengthLimit)
            if (flags and EMPTY_LOCAL != 0) add(EmailAddress.Warning.EmptyLocalPart)
            if (flags and NEEDS_QUOTES != 0) add(EmailAddress.Warning.QuotedStringInLocalPart)
        }
        return LocalEncoding(encoded, warnings)
    }

    @JvmStatic private fun parsed(local: String, domain: String, encoded: String, flags: Int) =
        EmailAddress(local, EmailDomain(domain), encoding(encoded, flags))

    @JvmStatic private fun fail(input: String, code: Int, position: Int) {
        val error = when (code) {
            1 -> EmailAddressParserError.UnexpectedEndOfInput
            2 -> EmailAddressParserError.ExpectedEndOfInput
            3 -> EmailAddressParserError.InvalidLocalPart
            4 -> EmailAddressParserError.InvalidDotString
            5 -> EmailAddressParserError.InvalidQuotedString
            6 -> EmailAddressParserError.InvalidDomainPart
            7 -> EmailAddressParserError.AddressLiteralsNotSupported
            8 -> EmailAddressParserError.LocalPartLengthExceeded
            9 -> EmailAddressParserError.DnsLabelLengthExceeded
            10 -> EmailAddressParserError.DomainLengthExceeded
            11 -> EmailAddressParserError.TotalLengthExceeded
            12 -> EmailAddressParserError.QuotedStringInLocalPart
            13 -> EmailAddressParserError.LocalPartRequiresQuotedString
            14 -> EmailAddressParserError.EmptyLocalPart
            15, 16, 17 -> EmailAddressParserError.UnexpectedCharacter
            18 -> throw OutOfMemoryError("Cannot allocate email address")
            else -> error("Unknown mailbox parser error $code")
        }
        val message = when (code) {
            15 -> "Expected '@' (64)"
            16 -> "Expected '\"' (34)"
            17 -> "Expected 'Let-dig'"
            else -> error.message
        }
        throw EmailAddressParserException(message, error, input, position)
    }
}
