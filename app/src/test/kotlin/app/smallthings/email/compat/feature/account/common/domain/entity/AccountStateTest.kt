package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.allowedAuthenticationTypes
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.prop
import org.junit.Test

class AccountStateTest {

    @Test
    fun `should default to null state`() {
        val accountState = AccountState()

        assertThat(accountState).all {
            prop(AccountState::emailAddress).isNull()
            prop(AccountState::incomingServerSettings).isNull()
            prop(AccountState::outgoingServerSettings).isNull()
            prop(AccountState::authorizationState).isNull()
            prop(AccountState::specialFolderSettings).isNull()
            prop(AccountState::displayOptions).isNull()
            prop(AccountState::syncOptions).isNull()
        }
    }
}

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

class AuthorizationStateTest {

    @Test
    fun `should default to null state`() {
        val authorizationState = AuthorizationState()

        assertThat(authorizationState.value).isNull()
    }
}

class ConnectionSecurityTest {

    @Test
    fun `should provide right default smtp port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Smtp.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 587L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 587L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 465L
                },
            )
        }
    }

    @Test
    fun `should provide right default imap port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Imap.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 143L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 143L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 993L
                },
            )
        }
    }

    @Test
    fun `should provide right default pop3 port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Pop3.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 110L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 110L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 995L
                },
            )
        }
    }

    @Test
    fun `picker keeps the persisted wire names and order`() {
        assertThat(ConnectionSecurity.entries.map { it.name }).isEqualTo(
            listOf("NONE", "STARTTLS_REQUIRED", "SSL_TLS_REQUIRED"),
        )
    }
}
