package app.smallthings.email.core.common.mail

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
            return EmailAddressParser(address, config).parse()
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
@Suppress("SwallowedException")
fun String.toEmailAddressOrNull(): EmailAddress? {
    return try {
        EmailAddress.parse(this, EmailAddressParserConfig.RELAXED)
    } catch (e: EmailAddressParserException) {
        null
    }
}

/**
 * Convert this string into an [EmailAddress] instance using [EmailAddressParserConfig.LIMITED].
 *
 * Use this when validating the email address a user wants to add to an account/identity.
 */
fun String.toUserEmailAddress() = EmailAddress.parse(this, EmailAddressParserConfig.LIMITED)
