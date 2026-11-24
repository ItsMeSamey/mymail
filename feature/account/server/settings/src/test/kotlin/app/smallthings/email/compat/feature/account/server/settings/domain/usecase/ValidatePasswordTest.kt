package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidatePasswordTest {

    private val testSubject = ValidatePassword()

    @Test
    fun `should succeed when password is set`() {
        val result = testSubject.execute("password")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when password is empty`() {
        val result = testSubject.execute("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePassword.ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun `should fail when password is blank`() {
        val result = testSubject.execute(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePassword.ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun boundarySpacesAndTabsAreValid() {
        assertThat(testSubject.execute(" \tsynthetic password\t ")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun lineBreaksAreRejectedAtAnyPosition() {
        for (password in listOf("\rsynthetic", "synthetic\n", "syn\rthetic", "syn\nthetic", "synthetic\r\n")) {
            assertThat(testSubject.execute(password)).isInstanceOf<Outcome.Failure<ValidationError>>()
                .prop(Outcome.Failure<ValidationError>::error)
                .isInstanceOf<ValidatePassword.ValidatePasswordError.ContainsLineBreak>()
        }
    }
}
