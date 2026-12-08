package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryValidator
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidatePasswordTest {

    private val testSubject = AccountAutoDiscoveryValidator()

    @Test
    fun `should succeed when password is set`() {
        val result = testSubject.validatePassword("password")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when password is empty`() {
        val result = testSubject.validatePassword("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun `should fail when password is blank`() {
        val result = testSubject.validatePassword(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun boundarySpacesAndTabsAreValid() {
        assertThat(testSubject.validatePassword(" \tsynthetic password\t ")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun lineBreaksAreRejectedAtAnyPosition() {
        val passwords = listOf(
            "\r", "\n", " \r\n\t", "\rsynthetic", "synthetic\n", "syn\rthetic", "syn\nthetic", "synthetic\r\n",
        )
        for (password in passwords) {
            assertThat(testSubject.validatePassword(password)).isInstanceOf<Outcome.Failure<ValidationError>>()
                .prop(Outcome.Failure<ValidationError>::error)
                .isInstanceOf<ValidatePasswordError.ContainsLineBreak>()
        }
    }
}
