package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.common.mail.AccountMailboxError
import assertk.assertions.isEqualTo
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateEmailAddressTest {

    @Test
    fun `should succeed when email address is valid`() {
        val result = MailboxNative.validateAccount("test@example.com")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when email address is blank`() {
        val result = MailboxNative.validateAccount(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Blank)
    }

    @Test
    fun `should fail when email address is using unnecessary quoting in local part`() {
        val result = MailboxNative.validateAccount("\"local-part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when email address requires quoted local part`() {
        val result = MailboxNative.validateAccount("\"local part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part is empty`() {
        val result = MailboxNative.validateAccount("\"\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv4 literal`() {
        val result = MailboxNative.validateAccount("user@[255.0.100.23]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv6 literal`() {
        val result = MailboxNative.validateAccount("user@[IPv6:2001:0db8:0000:0000:0000:ff00:0042:8329]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part contains non-ASCII character`() {
        val result = MailboxNative.validateAccount("töst@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when domain contains non-ASCII character`() {
        val result = MailboxNative.validateAccount("test@dömain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when email address is invalid`() {
        val result = MailboxNative.validateAccount("test")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Invalid)
    }
}
