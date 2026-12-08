package app.smallthings.email.compat.feature.account.common.domain.entity

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.allowedAuthenticationTypes
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import org.junit.Test

class AuthenticationTypeTest {

    @Test
    fun `stored methods retain their editor field requirements`() {
        for (method in AuthType.entries) {
            assertThat(method.isUsernameRequired).isEqualTo(method != AuthType.NONE)
            assertThat(method.isPasswordRequired).isEqualTo(method == AuthType.PLAIN || method == AuthType.CRAM_MD5)
        }
    }

    @Test
    fun `protocol pickers retain their order and supported methods`() {
        val basic = listOf(AuthType.PLAIN, AuthType.CRAM_MD5, AuthType.EXTERNAL)
        assertThat(IncomingProtocolType.POP3.allowedAuthenticationTypes).isEqualTo(basic)
        assertThat(IncomingProtocolType.IMAP.allowedAuthenticationTypes).isEqualTo(basic + AuthType.XOAUTH2)
        val state = OutgoingServerSettingsContract.State()
        val smtp = listOf(AuthType.NONE) + basic
        assertThat(state.copy(supportsOAuth2 = false).availableAuthenticationTypes).isEqualTo(smtp)
        assertThat(state.copy(supportsOAuth2 = true).availableAuthenticationTypes).isEqualTo(smtp + AuthType.XOAUTH2)
    }

    @Test
    fun `the native submit rule uses the stored method rather than its enum ordinal`() {
        for (protocol in ServerProtocol.entries) for (method in AuthType.entries) {
            for (username in listOf("", "person")) for (password in listOf("", "fixture")) {
                val state = ServerFormNative.validate(protocol, method, "mail.example", 993, username, password)
                val userOK = username.isNotEmpty() || protocol == ServerProtocol.Smtp && method == AuthType.NONE
                val passOK = password.isNotEmpty() || method !in listOf(AuthType.PLAIN, AuthType.CRAM_MD5)
                assertThat(state.valid).isEqualTo(userOK && passOK)
            }
        }
    }
}
