package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidatePasswordTest {

    @Test
    fun `should succeed when password is set`() {
        val result = ServerFormNative.validatePassword("password")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when password is empty`() {
        val result = ServerFormNative.validatePassword("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun `should fail when password is blank`() {
        val result = ServerFormNative.validatePassword(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun boundarySpacesAndTabsAreValid() {
        assertThat(ServerFormNative.validatePassword(" \tsynthetic password\t ")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun lineBreaksAreRejectedAtAnyPosition() {
        val passwords = listOf(
            "\r", "\n", " \r\n\t", "\rsynthetic", "synthetic\n", "syn\rthetic", "syn\nthetic", "synthetic\r\n",
        )
        for (password in passwords) {
            assertThat(ServerFormNative.validatePassword(password)).isInstanceOf<Outcome.Failure<ValidationError>>()
                .prop(Outcome.Failure<ValidationError>::error)
                .isInstanceOf<ValidatePasswordError.ContainsLineBreak>()
        }
    }
}
