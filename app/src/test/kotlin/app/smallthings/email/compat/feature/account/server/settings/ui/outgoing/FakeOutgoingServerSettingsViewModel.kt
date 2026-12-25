package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.ui.common.toInvalidEmailDomain
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class FakeOutgoingServerSettingsViewModel(
    override val mode: InteractionMode = InteractionMode.Create,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), ViewModel {

    val events = mutableListOf<Event>()

    override fun event(event: Event) {
        events.add(event)
    }

    fun effect(effect: Effect) {
        emitEffect(effect)
    }
}

class OutgoingServerSettingsStateMapperKtTest {

    @Test
    fun `only an SMTP source restores the outgoing server fields`() {
        val account = AccountState(emailAddress = "person@example.invalid")
        val original = SMTP_SERVER_SETTINGS.copy(host = "outgoing.example.invalid", port = 25252)
        for (type in listOf("smtp", "imap", "pop3", "demo", "")) {
            val state = account.copy(outgoingServerSettings = original.copy(type = type)).toOutgoingServerSettingsState()
            if (type == "smtp") {
                assertThat(state.server.value).isEqualTo(original.host)
                assertThat(state.port.value).isEqualTo(25252L)
            } else {
                assertThat(state.server).isEqualTo(account.toOutgoingServerSettingsState().server)
                assertThat(state.port.value).isEqualTo(465L)
            }
        }
    }

    @Test
    fun `editing security preserves the original protocol and a nondefault port`() {
        val source = SMTP_SERVER_SETTINGS
        for (stored in ConnectionSecurity.entries) {
            val settings = source.copy(connectionSecurity = stored, port = 25252)
            val state = AccountState(outgoingServerSettings = settings).toOutgoingServerSettingsState()
            assertThat(state.security).isEqualTo(stored)
            for (selected in ConnectionSecurity.entries) {
                val saved = state.copy(security = selected).toServerSettings()
                assertThat(saved.connectionSecurity).isEqualTo(selected)
                assertThat(saved.type).isEqualTo(settings.type)
                assertThat(saved.port).isEqualTo(25252)
            }
        }
    }


    @Suppress("MaxLineLength")
    @Test
    fun `should map to state with email as username and emailDomain With dot prefix as server name when server settings are null`() {
        val email = "test@example.com"
        val accountState = AccountState(
            emailAddress = email,
            outgoingServerSettings = null,
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Suppress("MaxLineLength")
    @Test
    fun `should map to state with password from incomingServerSettings and emailDomain With dot prefix as server name when outgoingServerSettings is null`() {
        val email = "test@domain.example"
        val accountState = AccountState(
            emailAddress = email,
            incomingServerSettings = IMAP_SERVER_SETTINGS,
            outgoingServerSettings = null,
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                password = StringInputField(value = INCOMING_SERVER_PASSWORD),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Test
    fun `should map to default state when outgoing server settings use an unsupported protocol`() {
        val email = "test@example.com"
        val accountState = AccountState(
            emailAddress = email,
            outgoingServerSettings = DEMO_SERVER_SETTINGS,
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                password = StringInputField(value = ""),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Test
    fun `should use password from incomingServerSettings when outgoing server settings use an unsupported protocol`() {
        val email = "test@example.com"
        val accountState = AccountState(
            emailAddress = email,
            incomingServerSettings = IMAP_SERVER_SETTINGS,
            outgoingServerSettings = DEMO_SERVER_SETTINGS,
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                password = StringInputField(value = INCOMING_SERVER_PASSWORD),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Test
    fun `should map from SMTP server settings to state`() {
        val accountState = AccountState(
            outgoingServerSettings = SMTP_SERVER_SETTINGS,
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(OUTGOING_STATE)
    }

    @Test
    fun `should use password from incomingServerSettings when outgoingServerSettings is missing a password`() {
        val accountState = AccountState(
            incomingServerSettings = IMAP_SERVER_SETTINGS,
            outgoingServerSettings = SMTP_SERVER_SETTINGS.copy(password = null),
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            OUTGOING_STATE.copy(
                password = StringInputField(value = INCOMING_SERVER_PASSWORD),
            ),
        )
    }

    @Test
    fun `should use empty password if neither incomingServerSettings nor outgoingServerSettings contain passwords`() {
        val accountState = AccountState(
            outgoingServerSettings = SMTP_SERVER_SETTINGS.copy(password = null),
        )

        val result = accountState.toOutgoingServerSettingsState()

        assertThat(result).isEqualTo(
            OUTGOING_STATE.copy(
                password = StringInputField(value = ""),
            ),
        )
    }

    @Test
    fun `maps state to SMTP settings with exact password bytes`() {
        val outgoingState = OUTGOING_STATE.copy(
            server = StringInputField(value = " smtp.example.org "),
            username = StringInputField(value = " user "),
            password = StringInputField(value = " password "),
        )

        val result = outgoingState.toServerSettings()

        assertThat(result).isEqualTo(SMTP_SERVER_SETTINGS.copy(password = " password "))
    }

    @Test
    fun changingHostPreservesUntouchedOutgoingPassword() {
        val password = " \tsynthetic password\t "
        val account = AccountState(outgoingServerSettings = SMTP_SERVER_SETTINGS.copy(password = password))
        val edited = account.toOutgoingServerSettingsState().copy(
            server = StringInputField(value = "changed.example.org"),
        )

        assertThat(edited.toServerSettings()).isEqualTo(
            SMTP_SERVER_SETTINGS.copy(host = "changed.example.org", password = password),
        )
    }

    @Test
    fun changingOutgoingAuthenticationToOAuthClearsPassword() {
        val state = OUTGOING_STATE.copy(authenticationType = AuthType.XOAUTH2)

        assertThat(state.toServerSettings().password).isNull()
    }

    @Test
    fun `password-only edit preserves stored padded identity fields`() {
        val settings = SMTP_SERVER_SETTINGS.copy(
            username = " padded identity ",
        )
        val account = AccountState(id = AccountIdFactory.create(), outgoingServerSettings = settings)
        val state = account.toOutgoingServerSettingsState()
        val result = state.copy(password = StringInputField(value = "replacement")).toServerSettings()

        assertThat(result.username).isEqualTo(" padded identity ")
        val directlyChangedUser = state.copy(username = StringInputField(value = " Other ")).toServerSettings()
        assertThat(directlyChangedUser.username).isEqualTo("Other")

        val setupResult = account.copy(id = null).toOutgoingServerSettingsState().toServerSettings()
        assertThat(setupResult.username).isEqualTo("padded identity")
    }

    private companion object {
        private val OUTGOING_STATE = State(
            server = StringInputField(value = "smtp.example.org"),
            port = NumberInputField(value = 587),
            security = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = StringInputField(value = "user"),
            password = StringInputField(value = "password"),
            clientCertificateAlias = null,
        )

        private val SMTP_SERVER_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.org",
            port = 587,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        private val DEMO_SERVER_SETTINGS = ServerSettings(
            type = "demo",
            host = "irrelevant",
            port = 23,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "irrelevant",
            password = "irrelevant",
            clientCertificateAlias = null,
        )

        private const val INCOMING_SERVER_PASSWORD = "incoming-password"
        private val IMAP_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.domain.example",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = INCOMING_SERVER_PASSWORD,
            clientCertificateAlias = null,
        )
    }
}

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
