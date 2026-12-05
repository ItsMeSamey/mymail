package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePortError
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidatePortTest {

    private fun validate(value: Long?) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthenticationType.PasswordCleartext,
        server = "mail.example", port = value, username = "fixture", password = "fixture", prefix = "",
    ).port

    @Test
    fun `should succeed when port is set`() {
        val result = validate(123L)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when port is negative`() {
        val result = validate(-1L)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port is zero`() {
        val result = validate(0)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port exceeds maximum`() {
        val result = validate(65536L)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port is null`() {
        val result = validate(null)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.EmptyPort>()
    }
}
