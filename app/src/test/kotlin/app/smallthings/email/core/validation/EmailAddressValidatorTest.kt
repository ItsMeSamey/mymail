package app.smallthings.email.legacy

import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.preferences.IdentitySettingsValidator
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.SettingsFile
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Test

class EmailAddressValidatorTest {
    @Test
    fun testEmailValidation() {
        // Most of the tests based on https://en.wikipedia.org/wiki/Email_address#Examples
        assertValidAddress("simple@example.com")
        assertValidAddress("very.common@example.com")
        assertValidAddress("disposable.style.email.with+symbol@example.com")
        assertValidAddress("other.email-with-hyphen@example.com")
        assertValidAddress("fully-qualified-domain@example.com")
        assertValidAddress("user.name+tag+sorting@example.com")
        assertValidAddress("example-indeed@strange-example.com")
        assertValidAddress("example-indeed@strange_example.com")
        assertValidAddress("example@1.com")
        assertValidAddress("admin@mailserver1")
        assertValidAddress("user@localserver")
        assertValidAddress("\"very.(),:;<>[]\\\".VERY.\\\"very@\\\\ \\\"very\\\".unusual\"@strange.example.com")
        assertValidAddress("\"()<>[]:,;@\\\\\\\"!#$%&'-/=?^_`{}| ~.a\"@example.org")
        assertValidAddress("\" \"@example.org")
        assertValidAddress("x@example.com")

        assertInvalidAddress("Abc.example.com")
        assertInvalidAddress("\"not\"right@example.com")
        assertInvalidAddress("john.doe@example..com")
        assertInvalidAddress("example@c.2")
        assertInvalidAddress("this\\ still\\\"not\\\\allowed@example.com")
        assertInvalidAddress("john..doe@example.com")
        assertInvalidAddress("invalidperiod.@example.com")
    }

    @Test
    fun importedIdentityRequiresAValidEmailButReplyToIsOptional() {
        Log.logger = TestLogger()
        val validator = IdentitySettingsValidator()
        val quoted = "\"a b\"@under_score.invalid"
        val identity = SettingsFile.Identity(null, quoted, null,
            mapOf("signature" to "", "signatureUse" to "false", "replyTo" to quoted))
        val valid = validator.validate(1, identity)
        assertEquals(quoted, valid.email)
        assertEquals(quoted, valid.settings["replyTo"])
        for (invalid in listOf(null, "", " name@example.invalid ")) {
            assertFailsWith<InvalidSettingValueException> { validator.validate(1, identity.copy(email = invalid)) }
        }
        for (replyTo in listOf("", "not a mailbox")) {
            val restored = validator.validate(1, identity.copy(settings = mapOf("replyTo" to replyTo)))
            assertEquals(quoted, restored.email)
            assertEquals(null, restored.settings["replyTo"])
        }
    }

    private fun assertValidAddress(input: String) {
        assertThat(input).transform { MailboxNative.isValidAddressOnly(it) }.isTrue()
    }

    private fun assertInvalidAddress(input: String) {
        assertThat(input).transform { MailboxNative.isValidAddressOnly(it) }.isFalse()
    }
}
