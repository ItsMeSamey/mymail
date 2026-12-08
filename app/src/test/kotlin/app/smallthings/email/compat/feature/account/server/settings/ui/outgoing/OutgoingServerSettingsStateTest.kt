package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import org.junit.Test

class OutgoingServerSettingsStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                server = StringInputField(),
                security = ConnectionSecurity.SSL_TLS_REQUIRED,
                port = NumberInputField(value = ServerProtocol.Smtp.defaultPort(ConnectionSecurity.SSL_TLS_REQUIRED)),
                authenticationType = AuthType.PLAIN,
                username = StringInputField(),
                password = StringInputField(),
                clientCertificateAlias = null,
            ),
        )
    }
}
