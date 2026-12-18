package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateUsernameTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = "mail.example", port = 993L, username = value, password = "fixture", prefix = "",
    ).username

    @Test
    fun `should succeed when username is set`() {
        val result = validate("username")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when username is empty`() {
        val result = validate("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateUsernameError.EmptyUsername>()
    }

    @Test
    fun `should fail when username is blank`() {
        val result = validate(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateUsernameError.EmptyUsername>()
    }
}
