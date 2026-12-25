package app.smallthings.email.core.common.mail

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess
import net.thunderbird.components.core.outcome.Outcome

// See RFC 5321, 4.5.3.1.3.
// The maximum length of 'Path' indirectly limits the length of 'Mailbox'.
internal const val MAXIMUM_EMAIL_ADDRESS_LENGTH = 254

// See RFC 5321, 4.5.3.1.1.
internal const val MAXIMUM_LOCAL_PART_LENGTH = 64

/**
 * Represents an email address.
 *
 * This class currently doesn't support internationalized domain names (RFC 5891) or non-ASCII local parts (RFC 6532).
 */
class EmailAddress internal constructor(
    val localPart: String,
    val domain: EmailDomain,
    encoding: LocalEncoding,
) {
    internal constructor(localPart: String, domain: EmailDomain) :
        this(localPart, domain, MailboxNative.format(localPart, domain.value.length))

    val encodedLocalPart: String = encoding.text
    val warnings: Set<Warning> = encoding.warnings

    val address: String
        get() = "$encodedLocalPart@$domain"

    val normalizedAddress: String
        get() = "$encodedLocalPart@${domain.normalized}"

    override fun toString(): String {
        return address
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as EmailAddress

        if (localPart != other.localPart) return false
        return domain == other.domain
    }

    override fun hashCode(): Int {
        var result = localPart.hashCode()
        result = 31 * result + domain.hashCode()
        return result
    }

    enum class Warning {
        /**
         * The local part exceeds the length limit (see RFC 5321, 4.5.3.1.1.).
         */
        LocalPartExceedsLengthLimit,

        /**
         * The email address exceeds the length limit (see RFC 5321, 4.5.3.1.3.; The maximum length of 'Path'
         * indirectly limits the length of 'Mailbox').
         */
        EmailAddressExceedsLengthLimit,

        /**
         * The local part requires using a quoted string.
         *
         * This is valid, but very uncommon. Using such a local part should be avoided whenever possible.
         */
        QuotedStringInLocalPart,

        /**
         * The local part is the empty string.
         *
         * Even if you want to allow quoted strings, you probably don't want to allow this.
         */
        EmptyLocalPart,
    }

    companion object {
        fun parse(address: String, config: EmailAddressParserConfig = EmailAddressParserConfig.RELAXED): EmailAddress {
            return MailboxNative.parse(address, config.nativeFlags)
        }
    }
}

/**
 * Converts this string to an [EmailAddress] instance using [EmailAddressParserConfig.RELAXED].
 */
fun String.toEmailAddressOrThrow() = EmailAddress.parse(this, EmailAddressParserConfig.RELAXED)

/**
 * Converts this string to an [EmailAddress] instance using [EmailAddressParserConfig.RELAXED].
 */
fun String.toEmailAddressOrNull(): EmailAddress? = MailboxNative.parseOrNull(this)

/**
 * Convert this string into an [EmailAddress] instance using [EmailAddressParserConfig.LIMITED].
 *
 * Use this when validating the email address a user wants to add to an account/identity.
 */
fun String.toUserEmailAddress() = EmailAddress.parse(this, EmailAddressParserConfig.LIMITED)

/**
 * Configuration to control the behavior when parsing an email address into [EmailAddress].
 *
 * @param isLocalPartLengthCheckEnabled When this is `true` the length of the local part is checked to make sure it
 * doesn't exceed the specified limit (see RFC 5321, 4.5.3.1.1.).
 *
 * @param isEmailAddressLengthCheckEnabled When this is `true` the length of the whole email address is checked to make
 * sure it doesn't exceed the specified limit (see RFC 5321, 4.5.3.1.3.; The maximum length of 'Path' indirectly limits
 * the length of 'Mailbox').
 *
 * @param isQuotedLocalPartAllowed When this is `true`, the parsing step allows email addresses with a local part
 * encoded as quoted string, e.g. `"foo bar"@domain.example`. Otherwise, the parser will throw an
 * [EmailAddressParserException] as soon as a quoted string is encountered.
 * Quoted strings in local parts are not widely used. It's recommended to disallow them whenever possible.
 *
 * @param isLocalPartRequiringQuotedStringAllowed Email addresses whose local part requires the use of a quoted string
 * are only allowed when this is `true`. This is separate from [isQuotedLocalPartAllowed] because one might want to
 * allow email addresses that unnecessarily use a quoted string, e.g. `"test"@domain.example`
 * ([isQuotedLocalPartAllowed] = `true`, [isLocalPartRequiringQuotedStringAllowed] = `false`; [EmailAddress] will not
 * retain the original form and treat this address exactly like `test@domain.example`). When allowing this, remember to
 * use the value of [EmailAddress.address] instead of retaining the original user input.
 *
 * The value of this property is ignored if [isQuotedLocalPartAllowed] is `false`.
 *
 * @param isEmptyLocalPartAllowed Email addresses with an empty local part (e.g. `""@domain.example`) are only allowed
 * if this value is `true`.
 *
 * The value of this property is ignored if at least one of [isQuotedLocalPartAllowed] and
 * [isLocalPartRequiringQuotedStringAllowed] is `false`.
 */
data class EmailAddressParserConfig(
    val isLocalPartLengthCheckEnabled: Boolean,
    val isEmailAddressLengthCheckEnabled: Boolean,
    val isQuotedLocalPartAllowed: Boolean,
    val isLocalPartRequiringQuotedStringAllowed: Boolean,
    val isEmptyLocalPartAllowed: Boolean = false,
) {
    internal val nativeFlags: Int
        get() = (if (isLocalPartLengthCheckEnabled) 1 else 0) or
            (if (isEmailAddressLengthCheckEnabled) 2 else 0) or
            (if (isQuotedLocalPartAllowed) 4 else 0) or
            (if (isLocalPartRequiringQuotedStringAllowed) 8 else 0) or
            (if (isEmptyLocalPartAllowed) 16 else 0)

    companion object {
        /**
         * This allows local parts requiring quoted strings and disables length checks for the local part and the
         * whole email address.
         */
        val RELAXED = EmailAddressParserConfig(
            isLocalPartLengthCheckEnabled = false,
            isEmailAddressLengthCheckEnabled = false,
            isQuotedLocalPartAllowed = true,
            isLocalPartRequiringQuotedStringAllowed = true,
            isEmptyLocalPartAllowed = false,
        )

        /**
         * This only allows a subset of valid email addresses. Use this when validating the email address a user wants
         * to add to an account/identity.
         */
        val LIMITED = EmailAddressParserConfig(
            isLocalPartLengthCheckEnabled = true,
            isEmailAddressLengthCheckEnabled = true,
            isQuotedLocalPartAllowed = false,
            isLocalPartRequiringQuotedStringAllowed = false,
            isEmptyLocalPartAllowed = false,
        )
    }
}

enum class EmailAddressParserError(internal val message: String) {
    UnexpectedEndOfInput("End of input reached unexpectedly"),
    ExpectedEndOfInput("Expected end of input"),
    InvalidLocalPart("Expected 'Dot-string' or 'Quoted-string'"),
    InvalidDotString("Expected 'Dot-string'"),
    InvalidQuotedString("Expected 'Quoted-string'"),
    InvalidDomainPart("Expected 'Domain' or 'address-literal'"),
    AddressLiteralsNotSupported("Address literals are not supported"),

    LocalPartLengthExceeded("Local part exceeds maximum length of $MAXIMUM_LOCAL_PART_LENGTH characters"),
    DnsLabelLengthExceeded("DNS labels exceeds maximum length of $MAXIMUM_DNS_LABEL_LENGTH characters"),
    DomainLengthExceeded("Domain exceeds maximum length of $MAXIMUM_DOMAIN_LENGTH characters"),
    TotalLengthExceeded("The email address exceeds the maximum length of $MAXIMUM_EMAIL_ADDRESS_LENGTH characters"),

    QuotedStringInLocalPart("Quoted string in local part is not allowed by config"),
    LocalPartRequiresQuotedString("Local part requiring the use of a quoted string is not allowed by config"),
    EmptyLocalPart("Empty local part is not allowed by config"),

    UnexpectedCharacter("Caller needs to provide message"),
}

class EmailAddressParserException internal constructor(
    message: String,
    val error: EmailAddressParserError,
    val input: String,
    val position: Int,
) : RuntimeException(message)

/**
 * Flags that can be applied to Messages.
 */
enum class Flag {
    DELETED,
    SEEN,
    ANSWERED,
    FLAGGED,
    DRAFT,
    RECENT,
    FORWARDED,

    // The following flags are for internal library use only.

    /**
     * Delete and remove from the LocalStore immediately.
     */
    X_DESTROYED,

    /**
     * Sending of an unsent message failed. It will be retried. Used to show status.
     */
    X_SEND_FAILED,

    /**
     * Sending of an unsent message is in progress.
     */
    X_SEND_IN_PROGRESS,

    /**
     * Indicates that a message is fully downloaded from the server and can be viewed normally.
     * This does not include attachments, which are never downloaded fully.
     */
    X_DOWNLOADED_FULL,

    /**
     * Indicates that a message is partially downloaded from the server and can be viewed but
     * more content is available on the server.
     * This does not include attachments, which are never downloaded fully.
     */
    X_DOWNLOADED_PARTIAL,

    /**
     * Indicates that the copy of a message to the Sent folder has started.
     */
    X_REMOTE_COPY_STARTED,

    /**
     * Messages with this flag have been migrated from database version 50 or earlier.
     * This earlier database format did not preserve the original mime structure of a
     * mail, which means messages migrated to the newer database structure may be
     * incomplete or broken.
     * TODO Messages with this flag should be redownloaded, if possible.
     */
    X_MIGRATED_FROM_V50,

    /**
     * This flag is used for drafts where the message should be sent as PGP/INLINE.
     */
    X_DRAFT_OPENPGP_INLINE,

    /**
     * This flag is added to messages when their subject is overridden with a decrypted one in the database.
     */
    X_SUBJECT_DECRYPTED,
}

/** Facts a stored row contributes to a folder download plan. Missing UIDs have no stored flags. */
enum class LocalDownloadFlags(internal val wire: Int) {
    PRESENT(1),
    DELETED(3),
    DOWNLOADED(5),
    DELETED_AND_DOWNLOADED(7),
    ;

    companion object {
        fun from(flags: Set<Flag>, deleted: Boolean = false): LocalDownloadFlags {
            val downloaded = Flag.X_DOWNLOADED_PARTIAL in flags || Flag.X_DOWNLOADED_FULL in flags
            return if (deleted || Flag.DELETED in flags) {
                if (downloaded) DELETED_AND_DOWNLOADED else DELETED
            } else {
                if (downloaded) DOWNLOADED else PRESENT
            }
        }
    }
}

internal class LocalEncoding(val text: String, val warnings: Set<EmailAddress.Warning>)

internal enum class AccountMailboxError : ValidationError { Blank, NotAllowed, InvalidOrUnsupported, Invalid }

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

object Protocols {
    const val IMAP = "imap"
    const val POP3 = "pop3"
    const val SMTP = "smtp"
}
