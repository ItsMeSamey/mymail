package app.smallthings.email.core.common.mail

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess
import net.thunderbird.components.core.outcome.Outcome

internal class LocalEncoding(val text: String, val warnings: Set<EmailAddress.Warning>)

internal enum class AccountMailboxError : ValidationError { Blank, NotAllowed, InvalidOrUnsupported, Invalid }
internal enum class RecipientMailboxResult { Accept, Skip, NonAscii }

internal object MailboxNative {
    init { MailNativeLibrary.load() }

    private const val LONG_LOCAL = 1
    private const val LONG_ADDRESS = 2
    private const val EMPTY_LOCAL = 4
    private const val NEEDS_QUOTES = 8
    private const val LAST_SYNTAX_ERROR = 17

    // The existing JNI entry returns all decoded and canonical components for any mailbox.
    fun parse(input: String, flags: Int): EmailAddress = parseEscaped(input, flags)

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
        val result = scan(input, flags)
        val position = result.toInt()
        val code = (result ushr 32).toInt() and Int.MAX_VALUE
        if (result < 0) {
            if (code in 1..LAST_SYNTAX_ERROR) return null
            fail(input, code, position)
        }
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

    private val platformQuotedCharacters by lazy { Regex("""[\p{Graph}\p{Blank}&&[^\x00-\x7f]]+""") }

    @JvmStatic
    fun isValidAddressOnly(text: CharSequence): Boolean {
        val input = text.toString()
        // Android and the host JVM use different Unicode tables for POSIX Graph and Blank.
        // A colon is legal only inside a quoted local part, including after an escape.
        val portableInput = if (input.startsWith('"') && input.any { it.code > 127 }) {
            platformQuotedCharacters.replace(input, ":")
        } else {
            input
        }
        return validIdentity(portableInput)
    }

    // Setup accepts a narrower mailbox syntax than incoming message recipients.
    fun validateAccount(input: String): ValidationOutcome = when (account(input)) {
        0 -> ValidationSuccess
        1 -> Outcome.Failure(AccountMailboxError.Blank)
        2 -> Outcome.Failure(AccountMailboxError.NotAllowed)
        3 -> Outcome.Failure(AccountMailboxError.InvalidOrUnsupported)
        4 -> Outcome.Failure(AccountMailboxError.Invalid)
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
