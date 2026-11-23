package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.toImapDefaultPort
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import org.junit.Test

class IncomingServerSettingsStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(),
                security = ConnectionSecurity.DEFAULT,
                port = NumberInputField(value = ConnectionSecurity.DEFAULT.toImapDefaultPort()),
                authenticationType = AuthenticationType.PasswordCleartext,
                username = StringInputField(),
                password = StringInputField(),
                clientCertificateAlias = null,
                imapAutodetectNamespaceEnabled = true,
                imapUseCompression = true,
                imapSendClientInfo = true,
            ),
        )
    }
}
