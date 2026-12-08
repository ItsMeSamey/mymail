package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryValidator
import app.smallthings.email.core.common.mail.AccountMailboxError
import assertk.assertions.isEqualTo
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateEmailAddressTest {

    private val testSubject = AccountAutoDiscoveryValidator()

    @Test
    fun `should succeed when email address is valid`() {
        val result = testSubject.validateEmailAddress("test@example.com")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when email address is blank`() {
        val result = testSubject.validateEmailAddress(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Blank)
    }

    @Test
    fun `should fail when email address is using unnecessary quoting in local part`() {
        val result = testSubject.validateEmailAddress("\"local-part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when email address requires quoted local part`() {
        val result = testSubject.validateEmailAddress("\"local part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part is empty`() {
        val result = testSubject.validateEmailAddress("\"\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv4 literal`() {
        val result = testSubject.validateEmailAddress("user@[255.0.100.23]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv6 literal`() {
        val result = testSubject.validateEmailAddress("user@[IPv6:2001:0db8:0000:0000:0000:ff00:0042:8329]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part contains non-ASCII character`() {
        val result = testSubject.validateEmailAddress("töst@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when domain contains non-ASCII character`() {
        val result = testSubject.validateEmailAddress("test@dömain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when email address is invalid`() {
        val result = testSubject.validateEmailAddress("test")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Invalid)
    }
}
