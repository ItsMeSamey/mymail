package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.ui.common.toInvalidEmailDomain
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class FakeIncomingServerSettingsViewModel(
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

class IncomingServerSettingsStateMapperKtTest {

    @Test
    fun `editing security preserves the original protocol and a nondefault port`() {
        for (source in listOf(IMAP_SERVER_SETTINGS, POP3_SERVER_SETTINGS)) {
            for (stored in ConnectionSecurity.entries) {
                val settings = source.copy(connectionSecurity = stored, port = 25252)
                val state = AccountState(incomingServerSettings = settings).toIncomingServerSettingsState()
                assertThat(state.security).isEqualTo(stored)
                for (selected in ConnectionSecurity.entries) {
                    val saved = state.copy(security = selected).toServerSettings()
                    assertThat(saved.connectionSecurity).isEqualTo(selected)
                    assertThat(saved.type).isEqualTo(settings.type)
                    assertThat(saved.port).isEqualTo(25252)
                }
            }
        }
    }


    @Suppress("MaxLineLength")
    @Test
    fun `should map to state with email as username and emailDomain With dot prefix as server name when server settings are null`() {
        val email = "test@example.com"
        val accountState = AccountState(
            emailAddress = email,
            incomingServerSettings = null,
        )

        val result = accountState.toIncomingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Test
    fun `should map to default state when incoming server settings use an unsupported protocol`() {
        val email = "test@example.com"
        val accountState = AccountState(
            emailAddress = email,
            incomingServerSettings = DEMO_SERVER_SETTINGS,
        )

        val result = accountState.toIncomingServerSettingsState()

        assertThat(result).isEqualTo(
            State(
                username = StringInputField(value = email),
                server = StringInputField(value = email.toInvalidEmailDomain()),
            ),
        )
    }

    @Test
    fun `should map from IMAP server settings to state`() {
        val serverSettings = AccountState(
            incomingServerSettings = IMAP_SERVER_SETTINGS,
        )

        val result = serverSettings.toIncomingServerSettingsState()

        assertThat(result).isEqualTo(INCOMING_IMAP_STATE)
    }

    @Test
    fun `a password-only edit preserves an absent manual namespace prefix`() {
        val settings = IMAP_SERVER_SETTINGS.copy(extra = IMAP_SERVER_SETTINGS.extra + mapOf(
            ImapStoreSettings.AUTODETECT_NAMESPACE_KEY to "false",
            ImapStoreSettings.PATH_PREFIX_KEY to null,
        ))
        val original = AccountState(incomingServerSettings = settings).toIncomingServerSettingsState()

        val passwordEdit = original.copy(password = StringInputField(value = "synthetic-replacement"))
            .toServerSettings()
        assertThat(passwordEdit.extra[ImapStoreSettings.AUTODETECT_NAMESPACE_KEY]).isEqualTo("false")
        assertThat(passwordEdit.extra[ImapStoreSettings.PATH_PREFIX_KEY]).isNull()

        val explicitBlankPrefix = original.copy(preserveAbsentImapPrefix = false).toServerSettings()
        assertThat(explicitBlankPrefix.extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo("")
    }

    @Test
    fun `maps state to IMAP settings with exact password bytes`() {
        val incomingState = INCOMING_IMAP_STATE.copy(
            server = StringInputField(value = " imap.example.org "),
            username = StringInputField(value = " user "),
            password = StringInputField(value = " password "),
            imapPrefix = StringInputField(value = " prefix "),
        )

        val result = incomingState.toServerSettings()

        assertThat(result).isEqualTo(IMAP_SERVER_SETTINGS.copy(password = " password "))
    }

    @Test
    fun `should map from POP3 server settings to state`() {
        val serverSettings = AccountState(
            incomingServerSettings = POP3_SERVER_SETTINGS,
        )

        val result = serverSettings.toIncomingServerSettingsState()

        assertThat(result).isEqualTo(INCOMING_POP3_STATE)
    }

    @Test
    fun `maps state to POP3 settings with exact password bytes`() {
        val incomingState = INCOMING_POP3_STATE.copy(
            server = StringInputField(value = " pop3.example.org "),
            username = StringInputField(value = " user "),
            password = StringInputField(value = " password "),
        )

        val result = incomingState.toServerSettings()

        assertThat(result).isEqualTo(POP3_SERVER_SETTINGS.copy(password = " password "))
    }


    @Test
    fun changingHostPreservesUntouchedIncomingPassword() {
        val password = " \tsynthetic password\t "
        for (original in listOf(IMAP_SERVER_SETTINGS, POP3_SERVER_SETTINGS)) {
            val account = AccountState(incomingServerSettings = original.copy(password = password))
            val edited = account.toIncomingServerSettingsState().copy(
                server = StringInputField(value = "changed.example.org"),
            )

            assertThat(edited.toServerSettings()).isEqualTo(
                original.copy(host = "changed.example.org", password = password),
            )
        }
    }

    @Test
    fun changingIncomingAuthenticationToOAuthClearsPassword() {
        val state = INCOMING_IMAP_STATE.copy(authenticationType = AuthType.XOAUTH2)

        assertThat(state.toServerSettings().password).isNull()
    }

    @Test
    fun `new accounts select Mobile explicitly`() {
        assertThat(State().imapClientIdPresetKey).isEqualTo(ClientIdPresets.EMAIL_MOBILE.key)
        assertThat(AccountState().toIncomingServerSettingsState().imapClientIdPresetKey)
            .isEqualTo(ClientIdPresets.EMAIL_MOBILE.key)
        assertThat(State().toServerSettings().extra[ImapStoreSettings.CLIENT_ID_PRESET_KEY])
            .isEqualTo(ClientIdPresets.EMAIL_MOBILE.key)
    }

    @Test
    fun `legacy inherited identities normalize to Mobile for both protocols`() {
        for (settings in listOf(IMAP_SERVER_SETTINGS, POP3_SERVER_SETTINGS)) {
            for (key in listOf(null, "", ClientIdPresets.DEFAULT_KEY)) {
                val extras = settings.extra - ImapStoreSettings.CLIENT_ID_PRESET_KEY
                val input = settings.copy(extra = extras + if (key == null) emptyMap()
                    else mapOf(ImapStoreSettings.CLIENT_ID_PRESET_KEY to key))
                val state = AccountState(incomingServerSettings = input).toIncomingServerSettingsState()
                assertThat(state.imapClientIdPresetKey).isEqualTo(ClientIdPresets.EMAIL_MOBILE.key)
                assertThat(state.toServerSettings().extra[ImapStoreSettings.CLIENT_ID_PRESET_KEY])
                    .isEqualTo(ClientIdPresets.EMAIL_MOBILE.key)
            }
        }
    }

    @Test
    fun `explicit identities remain unchanged for both protocols`() {
        val keys = listOf(ClientIdPresets.EMAIL_MOBILE.key, ClientIdPresets.EMAIL_DESKTOP.key,
            ClientIdPresets.CUSTOM_KEY, "future_profile")
        for (settings in listOf(IMAP_SERVER_SETTINGS, POP3_SERVER_SETTINGS)) {
            for (key in keys) {
                val input = settings.copy(extra = settings.extra + (ImapStoreSettings.CLIENT_ID_PRESET_KEY to key))
                val state = AccountState(incomingServerSettings = input).toIncomingServerSettingsState()
                assertThat(state.imapClientIdPresetKey).isEqualTo(key)
                assertThat(state.toServerSettings().extra[ImapStoreSettings.CLIENT_ID_PRESET_KEY]).isEqualTo(key)
            }
        }
    }

    @Test
    fun `POP3 custom identity round trips without IMAP protocol extras`() {
        val state = INCOMING_POP3_STATE.copy(
            authenticationType = AuthType.XOAUTH2,
            imapClientIdPresetKey = ClientIdPresets.CUSTOM_KEY,
            imapClientIdCustomName = StringInputField(value = " Custom client "),
            imapClientIdCustomVersion = StringInputField(value = " 2.0 "),
            imapClientIdOauthClientId = StringInputField(value = " custom-client-id "),
            imapClientIdOauthRedirectUri = StringInputField(value = " custom-app:/callback "),
        )
        val settings = state.toServerSettings()
        val expected = mapOf(
            ImapStoreSettings.CLIENT_ID_PRESET_KEY to ClientIdPresets.CUSTOM_KEY,
            ImapStoreSettings.CLIENT_ID_CUSTOM_NAME to "Custom client",
            ImapStoreSettings.CLIENT_ID_CUSTOM_VERSION to "2.0",
            ImapStoreSettings.CLIENT_ID_OAUTH_CLIENT_ID to "custom-client-id",
            ImapStoreSettings.CLIENT_ID_OAUTH_REDIRECT_URI to "custom-app:/callback",
        )
        assertThat(settings.extra).isEqualTo(expected)
        val restored = AccountState(incomingServerSettings = settings).toIncomingServerSettingsState()
        assertThat(restored.imapClientIdPresetKey).isEqualTo(ClientIdPresets.CUSTOM_KEY)
        assertThat(restored.imapClientIdCustomName.value).isEqualTo("Custom client")
        assertThat(restored.imapClientIdCustomVersion.value).isEqualTo("2.0")
        assertThat(restored.imapClientIdOauthClientId.value).isEqualTo("custom-client-id")
        assertThat(restored.imapClientIdOauthRedirectUri.value).isEqualTo("custom-app:/callback")
    }

    @Test
    fun `password-only edit preserves stored padded identity fields`() {
        val settings = IMAP_SERVER_SETTINGS.copy(
            username = " padded identity ",
            extra = IMAP_SERVER_SETTINGS.extra + mapOf(
                ImapStoreSettings.AUTODETECT_NAMESPACE_KEY to "false",
                ImapStoreSettings.PATH_PREFIX_KEY to " Archive/ ",
            ),
        )
        val account = AccountState(id = AccountIdFactory.create(), incomingServerSettings = settings)
        val state = account.toIncomingServerSettingsState()
        val result = state.copy(password = StringInputField(value = "replacement")).toServerSettings()

        assertThat(result.username).isEqualTo(" padded identity ")
        assertThat(result.extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo(" Archive/ ")

        val directlyChanged = state.copy(imapPrefix = StringInputField(value = " Other/ ")).toServerSettings()
        assertThat(directlyChanged.extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo("Other/")

        val directlyChangedUser = state.copy(username = StringInputField(value = " Other ")).toServerSettings()
        assertThat(directlyChangedUser.username).isEqualTo("Other")

        val setupResult = account.copy(id = null).toIncomingServerSettingsState().toServerSettings()
        assertThat(setupResult.username).isEqualTo("padded identity")
    }

    private companion object {
        private val INCOMING_IMAP_STATE = State(
            protocolType = IncomingProtocolType.IMAP,
            server = StringInputField(value = "imap.example.org"),
            port = NumberInputField(value = 993),
            security = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = StringInputField(value = "user"),
            password = StringInputField(value = "password"),
            clientCertificateAlias = null,
            imapAutodetectNamespaceEnabled = false,
            imapPrefix = StringInputField(value = "prefix"),
            imapUseCompression = true,
            imapSendClientInfo = true,
        )

        private val IMAP_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.org",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
            extra = ImapStoreSettings.createExtra(
                autoDetectNamespace = false,
                pathPrefix = "prefix",
                useCompression = true,
                sendClientInfo = true,
                clientIdPresetKey = ClientIdPresets.EMAIL_MOBILE.key,
            ),
        )

        private val INCOMING_POP3_STATE = State(
            protocolType = IncomingProtocolType.POP3,
            server = StringInputField(value = "pop3.example.org"),
            port = NumberInputField(value = 995),
            security = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = StringInputField(value = "user"),
            password = StringInputField(value = "password"),
            clientCertificateAlias = null,
        )

        private val POP3_SERVER_SETTINGS = ServerSettings(
            type = "pop3",
            host = "pop3.example.org",
            port = 995,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
            extra = mapOf(ImapStoreSettings.CLIENT_ID_PRESET_KEY to ClientIdPresets.EMAIL_MOBILE.key),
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
    }
}

class IncomingServerSettingsStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(),
                security = ConnectionSecurity.SSL_TLS_REQUIRED,
                port = NumberInputField(value = ServerProtocol.Imap.defaultPort(ConnectionSecurity.SSL_TLS_REQUIRED)),
                authenticationType = AuthType.PLAIN,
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
