package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsValidator
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsValidator
import app.smallthings.email.core.validation.input.StringInputField
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateUsernameTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthenticationType.PasswordCleartext,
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

    @Test
    fun `incoming validates the username that would be saved`() {
        val validator = IncomingServerSettingsValidator()
        for (lineBreak in listOf("\r", "\n", "\r\n")) {
            val pasted = IncomingServerSettingsContract.State(username = StringInputField("one${lineBreak}two"))
            assertThat(validator.validate(pasted).username).isInstanceOf<Outcome.Failure<ValidationError>>()
                .prop(Outcome.Failure<ValidationError>::error)
                .isInstanceOf<ValidateUsernameError.ContainsLineBreak>()
            val trimmed = pasted.copy(username = StringInputField("${lineBreak}fixture${lineBreak}"))
            assertThat(validator.validate(trimmed).username).isInstanceOf<Outcome.Success<Unit>>()
        }
    }

    @Test
    fun `SMTP no-auth discards the inactive username`() {
        val state = OutgoingServerSettingsContract.State(
            username = StringInputField("one\r\ntwo"),
            authenticationType = AuthenticationType.None,
        )
        assertThat(OutgoingServerSettingsValidator().validate(state).username).isInstanceOf<Outcome.Success<Unit>>()
    }
}
