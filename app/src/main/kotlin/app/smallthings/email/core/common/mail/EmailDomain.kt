package app.smallthings.email.core.common.mail

import app.smallthings.email.core.common.net.Domain

// See RFC 1035, 2.3.4.
// For the string representation used in emails (labels separated by dots, no final dot allowed), we end up with a
// maximum of 253 characters.
internal const val MAXIMUM_DOMAIN_LENGTH = 253

// See RFC 1035, 2.3.4.
internal const val MAXIMUM_DNS_LABEL_LENGTH = 63

/**
 * The domain part of an email address.
 *
 * @param value String representation of the email domain with the original capitalization.
 */
class EmailDomain internal constructor(val value: String) {
    /**
     * The normalized (converted to lower case) string representation of this email domain.
     */
    val normalized: String = value.lowercase()

    /**
     * Returns this email domain with the original capitalization.
     *
     * @see value
     */
    override fun toString(): String = value

    /**
     * Compares the normalized string representations of two [EmailDomain] instances.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as EmailDomain

        return normalized == other.normalized
    }

    override fun hashCode(): Int {
        return normalized.hashCode()
    }

    companion object {
        /**
         * Parses the string representation of an email domain.
         *
         * @throws EmailAddressParserException in case of an error.
         */
        fun parse(domain: String): EmailDomain {
            MailboxNative.checkDomain(domain)
            return EmailDomain(domain)
        }
    }
}

fun EmailDomain.toDomain() = Domain(value)
