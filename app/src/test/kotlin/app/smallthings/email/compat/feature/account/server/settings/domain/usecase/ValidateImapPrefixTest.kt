package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateImapPrefixError
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import org.junit.Test

class ValidateImapPrefixTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = "mail.example", port = 993L, username = "fixture", password = "fixture", prefix = value,
    )

    @Test
    fun `should success when imap prefix is set`() {
        val result = validate("imap")

        assertThat(result.valid).isTrue()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when imap prefix is empty`() {
        val result = validate("")

        assertThat(result.valid).isTrue()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when imap prefix is blank`() {
        val result = validate(" ")

        assertThat(result.valid).isFalse()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateImapPrefixError.BlankImapPrefix>()
    }
}
