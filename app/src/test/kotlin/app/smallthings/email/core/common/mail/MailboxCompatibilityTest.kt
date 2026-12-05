package app.smallthings.email.core.common.mail

import app.smallthings.email.legacy.EmailAddressValidator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MailboxCompatibilityTest {
    @Test
    fun `invalid escape advances exactly one UTF-16 unit`() {
        for (invalid in listOf("😀", "\uD800", "\uDC00")) {
            val input = "\"x\\$invalid\"@example.invalid"
            val error = assertFailsWith<EmailAddressParserException> { EmailAddress.parse(input) }
            assertEquals(EmailAddressParserError.InvalidQuotedString, error.error)
            assertEquals(4, error.position)
            assertEquals(input, error.input)
        }
    }

    @Test
    fun `DNS A-label preserves original case and internationalized input stays unsupported`() {
        val result = EmailAddress.parse("User@XN--BCHER-KVA.invalid")
        assertEquals("User@XN--BCHER-KVA.invalid", result.address)
        assertEquals("User@xn--bcher-kva.invalid", result.normalizedAddress)
        assertEquals(null, "User@bücher.invalid".toEmailAddressOrNull())
    }

    @Test
    fun `identity profile preserves platform quoted character classes`() {
        val validator = EmailAddressValidator()
        val quotedCharacter = Regex("""[\p{Graph}\p{Blank}]""")
        for (symbol in listOf("é", "😀", "\u00a0", "\u200b", "\uD800")) {
            assertEquals(quotedCharacter.matches(symbol), validator.isValidAddressOnly("\"x\\$symbol\"@host"))
            assertFalse(validator.isValidAddressOnly("x$symbol@host"))
        }
        assertTrue(validator.isValidAddressOnly("\"\t\"@under_score.invalid"))
        assertEquals(null, "\"\t\"@under_score.invalid".toEmailAddressOrNull())
    }
}
