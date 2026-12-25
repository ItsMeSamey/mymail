package app.smallthings.email.core.common.mail

import app.smallthings.email.core.common.mail.EmailAddress.Warning
import app.smallthings.email.core.common.mail.EmailAddressParserError.DnsLabelLengthExceeded
import app.smallthings.email.core.common.mail.EmailAddressParserError.DomainLengthExceeded
import app.smallthings.email.core.common.mail.EmailAddressParserError.ExpectedEndOfInput
import app.smallthings.email.core.common.mail.EmailAddressParserError.UnexpectedCharacter
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isSameInstanceAs
import assertk.assertions.prop
import kotlin.test.Test

class EmailAddressTest {
    @Test
    fun `simple email address`() {
        val domain = EmailDomain("DOMAIN.example")
        val emailAddress = EmailAddress(localPart = "user", domain = domain)

        assertThat(emailAddress.localPart).isEqualTo("user")
        assertThat(emailAddress.encodedLocalPart).isEqualTo("user")
        assertThat(emailAddress.domain).isSameInstanceAs(domain)
        assertThat(emailAddress.address).isEqualTo("user@DOMAIN.example")
        assertThat(emailAddress.normalizedAddress).isEqualTo("user@domain.example")
        assertThat(emailAddress.toString()).isEqualTo("user@DOMAIN.example")
        assertThat(emailAddress.warnings).isEmpty()
    }

    @Test
    fun `local part that requires use of quoted string`() {
        val emailAddress = EmailAddress(localPart = "foo bar", domain = EmailDomain("domain.example"))

        assertThat(emailAddress.localPart).isEqualTo("foo bar")
        assertThat(emailAddress.encodedLocalPart).isEqualTo("\"foo bar\"")
        assertThat(emailAddress.address).isEqualTo("\"foo bar\"@domain.example")
        assertThat(emailAddress.normalizedAddress).isEqualTo("\"foo bar\"@domain.example")
        assertThat(emailAddress.toString()).isEqualTo("\"foo bar\"@domain.example")
        assertThat(emailAddress.warnings).containsExactlyInAnyOrder(Warning.QuotedStringInLocalPart)
    }

    @Test
    fun `empty local part`() {
        val emailAddress = EmailAddress(localPart = "", domain = EmailDomain("domain.example"))

        assertThat(emailAddress.localPart).isEqualTo("")
        assertThat(emailAddress.encodedLocalPart).isEqualTo("\"\"")
        assertThat(emailAddress.address).isEqualTo("\"\"@domain.example")
        assertThat(emailAddress.normalizedAddress).isEqualTo("\"\"@domain.example")
        assertThat(emailAddress.toString()).isEqualTo("\"\"@domain.example")
        assertThat(emailAddress.warnings).containsExactlyInAnyOrder(
            Warning.QuotedStringInLocalPart,
            Warning.EmptyLocalPart,
        )
    }

    @Test
    fun `equals() does case-insensitive domain comparison`() {
        val emailAddress1 = EmailAddress(localPart = "user", domain = EmailDomain("domain.example"))
        val emailAddress2 = EmailAddress(localPart = "user", domain = EmailDomain("DOMAIN.example"))

        assertThat(emailAddress2).isEqualTo(emailAddress1)
    }
}

class EmailDomainParserTest {
    @Test
    fun `simple domain`() {
        val emailDomain = parseEmailDomain("DOMAIN.example")

        assertThat(emailDomain.value).isEqualTo("DOMAIN.example")
        assertThat(emailDomain.normalized).isEqualTo("domain.example")
    }

    @Test
    fun `label starting with hyphen`() {
        assertFailure {
            parseEmailDomain("-domain.example")
        }.isInstanceOf<EmailAddressParserException>().all {
            prop(EmailAddressParserException::error).isEqualTo(UnexpectedCharacter)
            prop(EmailAddressParserException::position).isEqualTo(0)
            hasMessage("Expected 'Let-dig'")
        }
    }

    @Test
    fun `label ending with hyphen`() {
        assertFailure {
            parseEmailDomain("domain-.example")
        }.isInstanceOf<EmailAddressParserException>().all {
            prop(EmailAddressParserException::error).isEqualTo(UnexpectedCharacter)
            prop(EmailAddressParserException::position).isEqualTo(7)
            hasMessage("Expected 'Let-dig'")
        }
    }

    @Test
    fun `label exceeds maximum size`() {
        assertFailure {
            parseEmailDomain("1xxxxxxxxx2xxxxxxxxx3xxxxxxxxx4xxxxxxxxx5xxxxxxxxx6xxxxxxxxx1234.example")
        }.isInstanceOf<EmailAddressParserException>().all {
            prop(EmailAddressParserException::error).isEqualTo(DnsLabelLengthExceeded)
            prop(EmailAddressParserException::position).isEqualTo(64)
            hasMessage("DNS labels exceeds maximum length of 63 characters")
        }
    }

    @Test
    fun `domain exceeds maximum size`() {
        assertFailure {
            parseEmailDomain(
                "1xxxxxxxxx2xxxxxxxxx3xxxxxxxxx4xxxxxxxxx5xxxxxxxxx6xxxxxxxxx123." +
                    "1xxxxxxxxx2xxxxxxxxx3xxxxxxxxx4xxxxxxxxx5xxxxxxxxx6xxxxxxxxx123." +
                    "1xxxxxxxxx2xxxxxxxxx3xxxxxxxxx4xxxxxxxxx5xxxxxxxxx6xxxxxxxxx123." +
                    "1xxxxxxxxx2xxxxxxxxx3xxxxxxxxx4xxxxxxxxx5xxxxxxxxx6xxxxxxxxx12",
            )
        }.isInstanceOf<EmailAddressParserException>().all {
            prop(EmailAddressParserException::error).isEqualTo(DomainLengthExceeded)
            prop(EmailAddressParserException::position).isEqualTo(254)
            hasMessage("Domain exceeds maximum length of 253 characters")
        }
    }

    @Test
    fun `input contains additional character`() {
        assertFailure {
            parseEmailDomain("domain.example#")
        }.isInstanceOf<EmailAddressParserException>().all {
            prop(EmailAddressParserException::error).isEqualTo(ExpectedEndOfInput)
            prop(EmailAddressParserException::position).isEqualTo(14)
            hasMessage("Expected end of input")
        }
    }

    private fun parseEmailDomain(domain: String): EmailDomain {
        return EmailDomain.parse(domain)
    }
}
