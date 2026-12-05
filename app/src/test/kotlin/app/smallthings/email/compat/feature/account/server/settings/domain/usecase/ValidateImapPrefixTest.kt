package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateImapPrefixError
import assertk.assertThat
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateImapPrefixTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthenticationType.PasswordCleartext,
        server = "mail.example", port = 993L, username = "fixture", password = "fixture", prefix = value,
    ).imapPrefix

    @Test
    fun `should success when imap prefix is set`() {
        val result = validate("imap")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when imap prefix is empty`() {
        val result = validate("")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when imap prefix is blank`() {
        val result = validate(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateImapPrefixError.BlankImapPrefix>()
    }
}
