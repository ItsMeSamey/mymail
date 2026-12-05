package app.smallthings.email.core.common.mail

// See RFC 1035, 2.3.4.
// For the string representation used in emails (labels separated by dots, no final dot allowed), we end up with a
// maximum of 253 characters.
internal const val MAXIMUM_DOMAIN_LENGTH = 253

// See RFC 1035, 2.3.4.
internal const val MAXIMUM_DNS_LABEL_LENGTH = 63

internal class EmailDomainParser(private val input: String) {
    fun parseDomain(): EmailDomain {
        MailboxNative.checkDomain(input)
        return EmailDomain(input)
    }
}
