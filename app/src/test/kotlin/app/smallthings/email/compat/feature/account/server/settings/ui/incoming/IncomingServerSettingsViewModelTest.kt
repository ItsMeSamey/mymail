package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateServerError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePortError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateImapPrefixError
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.assertThatAndMviTurbinesConsumed
import app.smallthings.email.core.android.testing.mvi.eventStateTest
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField

class IncomingServerSettingsViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `binding keeps the stored username until the user edits it`() {
        val username = " padded identity "
        val subject = createTestSubject(
            initialState = State(username = StringInputField(value = username), originalUsername = username),
        )

        subject.event(Event.UsernameChanged(username))
        assertThat(subject.state.value.toServerSettings().username).isEqualTo(username)

        subject.event(Event.UsernameChanged("different"))
        subject.event(Event.UsernameChanged(username))
        assertThat(subject.state.value.toServerSettings().username).isEqualTo("padded identity")
    }

    @Test
    fun `binding keeps the stored manual namespace prefix until the user edits it`() {
        val prefix = " Archive/ "
        val subject = createTestSubject(
            initialState = State(
                imapAutodetectNamespaceEnabled = false,
                imapPrefix = StringInputField(value = prefix),
                originalManualImapPrefix = prefix,
            ),
        )

        subject.event(Event.ImapPrefixChanged(prefix))
        assertThat(subject.state.value.toServerSettings().extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo(prefix)

        subject.event(Event.ImapPrefixChanged("different"))
        subject.event(Event.ImapPrefixChanged(prefix))
        assertThat(subject.state.value.toServerSettings().extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo("Archive/")
    }

    @Test
    fun `submitting with an unchanged persisted whitespace-only manual prefix keeps it`() = runMviTest {
        val account = accountWithWhitespaceOnlyManualPrefix()
        val initialState = account.toIncomingServerSettingsState()
        val repository = InMemoryAccountStateRepository(account)
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)
        turbines.awaitStateItem()

        val saved = checkNotNull(repository.getState().incomingServerSettings)
        assertThat(saved.extra[ImapStoreSettings.PATH_PREFIX_KEY]).isEqualTo(" ")
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    @Test
    fun `submitting an edited whitespace-only manual prefix is rejected`() = runMviTest {
        val account = accountWithWhitespaceOnlyManualPrefix()
        val initialState = account.toIncomingServerSettingsState()
        val repository = InMemoryAccountStateRepository(account)
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.ImapPrefixChanged("  "))
        turbines.awaitStateItem()
        subject.event(Event.OnNextClicked)

        assertThat(repository.getState()).isEqualTo(account)
        assertThatAndMviTurbinesConsumed(turbines.awaitStateItem().imapPrefix.error, turbines) {
            isEqualTo(ValidateImapPrefixError.BlankImapPrefix)
        }
    }

    private fun accountWithWhitespaceOnlyManualPrefix(): AccountState {
        val settings = State(
            server = StringInputField("mail.example"),
            username = StringInputField("fixture"),
            password = StringInputField("fixture"),
            imapAutodetectNamespaceEnabled = false,
        ).toServerSettings()
        return AccountState(
            id = AccountIdFactory.create(),
            incomingServerSettings = settings.copy(
                extra = settings.extra + (ImapStoreSettings.PATH_PREFIX_KEY to " "),
            ),
        )
    }

    @Test
    fun `should load account setup state when LoadAccountState event is received`() = runMviTest {
        val accountState = AccountState(
            emailAddress = "test@example.com",
            incomingServerSettings = ServerSettings(
                "imap",
                "imap.example.com",
                123,
                ConnectionSecurity.SSL_TLS_REQUIRED,
                AuthType.PLAIN,
                "username",
                "password",
                clientCertificateAlias = null,
                extra = ImapStoreSettings.createExtra(
                    autoDetectNamespace = true,
                    pathPrefix = null,
                    useCompression = true,
                    sendClientInfo = true,
                ),
            ),
        )
        val repository = InMemoryAccountStateRepository(
            state = AccountState(),
        )
        val testSubject = createTestSubject(
            repository = repository,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, State())

        repository.setState(accountState)

        testSubject.event(Event.LoadAccountState)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitStateItem(),
            turbines = turbines,
        ) {
            isEqualTo(
                State(
                    protocolType = IncomingProtocolType.IMAP,
                    server = StringInputField(value = "imap.example.com"),
                    security = ConnectionSecurity.SSL_TLS_REQUIRED,
                    port = NumberInputField(value = 123L),
                    authenticationType = AuthType.PLAIN,
                    username = StringInputField(value = "username"),
                    password = StringInputField(value = "password"),
                    imapAutodetectNamespaceEnabled = true,
                    imapPrefix = StringInputField(value = ""),
                    imapUseCompression = true,
                    imapSendClientInfo = true,
                ),
            )
        }
    }

    @Test
    fun `should change protocol, security and port when ProtocolTypeChanged event is received`() = runMviTest {
        val initialState = State(
            security = ConnectionSecurity.STARTTLS_REQUIRED,
            port = NumberInputField(value = ServerProtocol.Imap.defaultPort(ConnectionSecurity.STARTTLS_REQUIRED)),
        )
        val testSubject = createTestSubject(initialState)

        eventStateTest(
            viewModel = testSubject,
            initialState = initialState,
            event = Event.ProtocolTypeChanged(IncomingProtocolType.POP3),
            expectedState = State(
                protocolType = IncomingProtocolType.POP3,
                security = ConnectionSecurity.SSL_TLS_REQUIRED,
                port = NumberInputField(value = ServerProtocol.Pop3.defaultPort(ConnectionSecurity.SSL_TLS_REQUIRED)),
            ),
        )
    }

    @Test
    fun `should change state when ServerChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.ServerChanged("server"),
            expectedState = State(server = StringInputField(value = "server")),
        )
    }

    @Test
    fun `should change security and port when SecurityChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.SecurityChanged(ConnectionSecurity.STARTTLS_REQUIRED),
            expectedState = State(
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = ServerProtocol.Imap.defaultPort(ConnectionSecurity.STARTTLS_REQUIRED)),
            ),
        )
    }

    @Test
    fun `should change state when PortChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.PortChanged(456L),
            expectedState = State(port = NumberInputField(value = 456L)),
        )
    }

    @Test
    fun `should change authentication type when AuthenticationTypeChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.AuthenticationTypeChanged(AuthType.CRAM_MD5),
            expectedState = State(authenticationType = AuthType.CRAM_MD5),
        )
    }

    @Test
    fun `should change state when UsernameChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.UsernameChanged("username"),
            expectedState = State(username = StringInputField(value = "username")),
        )
    }

    @Test
    fun `should change state when PasswordChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.PasswordChanged("password"),
            expectedState = State(password = StringInputField(value = "password")),
        )
    }

    @Test
    fun `should change state when ClientCertificateChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.ClientCertificateChanged("clientCertificate"),
            expectedState = State(clientCertificateAlias = "clientCertificate"),
        )
    }

    @Test
    fun `should change state when ImapAutoDetectNamespaceChanged event is received`() = runMviTest {
        val initialState = State(imapAutodetectNamespaceEnabled = true)
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = State(imapAutodetectNamespaceEnabled = true),
            event = Event.ImapAutoDetectNamespaceChanged(false),
            expectedState = State(imapAutodetectNamespaceEnabled = false),
        )
    }

    @Test
    fun `should change state when ImapPrefixChanged event is received`() = runMviTest {
        val initialState = State()
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.ImapPrefixChanged("imapPrefix"),
            expectedState = State(imapPrefix = StringInputField(value = "imapPrefix")),
        )
    }

    @Test
    fun `should change state when ImapUseCompressionChanged event is received`() = runMviTest {
        val initialState = State(imapUseCompression = true)
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.ImapUseCompressionChanged(false),
            expectedState = State(imapUseCompression = false),
        )
    }

    @Test
    fun `should change state when ImapSendClientInfoChanged event is received`() = runMviTest {
        val initialState = State(imapSendClientInfo = true)
        eventStateTest(
            viewModel = createTestSubject(initialState),
            initialState = initialState,
            event = Event.ImapSendClientInfoChanged(false),
            expectedState = State(imapSendClientInfo = false),
        )
    }

    @Test
    fun `should save state emit effect NavigateNext when OnNextClicked is received and input valid`() = runMviTest {
        val initialState = State(
            server = StringInputField("imap.example.test"),
            username = StringInputField("fixture-user"),
            password = StringInputField("fixture-pass"),
        )
        val repository = InMemoryAccountStateRepository()
        val testSubject = createTestSubject(
            initialState = initialState,
            repository = repository,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnNextClicked)

        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(value = "imap.example.test", isValid = true),
                port = NumberInputField(value = 993L, isValid = true),
                authenticationType = AuthType.PLAIN,
                username = StringInputField(value = "fixture-user", isValid = true),
                password = StringInputField(value = "fixture-pass", isValid = true),
                imapPrefix = StringInputField(value = "", isValid = true),
            ),
        )

        assertThat(repository.getState()).isEqualTo(
            AccountState(
                incomingServerSettings = ServerSettings(
                    type = "imap",
                    host = "imap.example.test",
                    port = 993,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "fixture-user",
                    password = "fixture-pass",
                    clientCertificateAlias = null,
                    extra = ImapStoreSettings.createExtra(
                        autoDetectNamespace = true,
                        pathPrefix = null,
                        useCompression = true,
                        sendClientInfo = true,
                        clientIdPresetKey = ClientIdPresets.EMAIL_MOBILE.key,
                    ),
                ),
            ),
        )

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitEffectItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateNext)
        }
    }

    @Test
    fun `should save state and emit effect NavigateNext when OnNextClicked is received and input valid with OAuth`() =
        runMviTest {
            val initialState = State(
                server = StringInputField("imap.example.test"),
                username = StringInputField("fixture-user"),
                authenticationType = AuthType.XOAUTH2,
            )
            val repository = InMemoryAccountStateRepository()
            val testSubject = createTestSubject(
                initialState = initialState,
                repository = repository,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.OnNextClicked)

            assertThat(turbines.awaitStateItem()).isEqualTo(
                State(
                    protocolType = IncomingProtocolType.IMAP,
                    server = StringInputField(value = "imap.example.test", isValid = true),
                    port = NumberInputField(value = 993L, isValid = true),
                    authenticationType = AuthType.XOAUTH2,
                    username = StringInputField(value = "fixture-user", isValid = true),
                    password = StringInputField(value = "", isValid = true),
                    imapPrefix = StringInputField(value = "", isValid = true),
                ),
            )

            assertThat(repository.getState()).isEqualTo(
                AccountState(
                    emailAddress = null,
                    incomingServerSettings = ServerSettings(
                        type = "imap",
                        host = "imap.example.test",
                        port = 993,
                        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                        authenticationType = AuthType.XOAUTH2,
                        username = "fixture-user",
                        password = null,
                        clientCertificateAlias = null,
                        extra = ImapStoreSettings.createExtra(
                            autoDetectNamespace = true,
                            pathPrefix = null,
                            useCompression = true,
                            sendClientInfo = true,
                            clientIdPresetKey = ClientIdPresets.EMAIL_MOBILE.key,
                        ),
                    ),
                ),
            )

            assertThatAndMviTurbinesConsumed(
                actual = turbines.awaitEffectItem(),
                turbines = turbines,
            ) {
                isEqualTo(Effect.NavigateNext)
            }
        }

    @Test
    fun `invalid POP3 submission exposes every field error without replacing staged settings`() = runMviTest {
        val saved = State(
            server = StringInputField("original.example.test"),
            username = StringInputField("original-user"),
            password = StringInputField("original-pass"),
        ).toServerSettings()
        val staged = AccountState(incomingServerSettings = saved)
        val repository = InMemoryAccountStateRepository(staged)
        val initialState = State(
            protocolType = IncomingProtocolType.POP3,
            port = NumberInputField(),
            imapPrefix = StringInputField(" "),
        )
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)

        assertThat(repository.getState()).isEqualTo(staged)
        assertThatAndMviTurbinesConsumed(turbines.awaitStateItem(), turbines) {
            isEqualTo(
                initialState.copy(
                    server = StringInputField(error = ValidateServerError.EmptyServer),
                    port = NumberInputField(error = ValidatePortError.EmptyPort),
                    username = StringInputField(error = ValidateUsernameError.EmptyUsername),
                    password = StringInputField(error = ValidatePasswordError.EmptyPassword),
                    imapPrefix = StringInputField(" ", error = ValidateImapPrefixError.BlankImapPrefix),
                ),
            )
        }
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val testSubject = createTestSubject(State())
        val turbines = turbinesWithInitialStateCheck(testSubject, State())

        testSubject.event(Event.OnBackClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitEffectItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateBack)
        }
    }

    @Test
    fun `changing OAuth client clears only the editing transaction authorization`() = runMviTest {
        val original = State(
            server = StringInputField("imap.example.test"),
            username = StringInputField("fixture-user"),
            authenticationType = AuthType.XOAUTH2,
            imapClientIdPresetKey = "thunderbird_mobile",
        )
        val saved = AccountState(
            incomingServerSettings = original.toServerSettings(),
            authorizationState = app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState("saved-token-state"),
        )
        val repository = InMemoryAccountStateRepository(saved)
        val changed = original.copy(imapClientIdPresetKey = "thunderbird_desktop")
        val subject = createTestSubject(initialState = changed, repository = repository)
        val turbines = turbinesWithInitialStateCheck(subject, changed)

        subject.event(Event.OnNextClicked)
        turbines.awaitStateItem()

        assertThat(repository.getState().authorizationState)
            .isEqualTo(app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState(null))
        assertThat(saved.authorizationState?.value).isEqualTo("saved-token-state")
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    @Test
    fun `changing protocol identity without changing OAuth client keeps authorization`() = runMviTest {
        val original = State(
            server = StringInputField("imap.example.test"),
            username = StringInputField("fixture-user"),
            authenticationType = AuthType.XOAUTH2,
            imapClientIdPresetKey = "custom",
            imapClientIdOauthClientId = StringInputField("same-registration"),
        )
        val saved = AccountState(
            incomingServerSettings = original.toServerSettings(),
            authorizationState = app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState("saved-token-state"),
        )
        val repository = InMemoryAccountStateRepository(saved)
        val changed = original.copy(imapClientIdCustomName = StringInputField("New client name"))
        val subject = createTestSubject(initialState = changed, repository = repository)
        val turbines = turbinesWithInitialStateCheck(subject, changed)

        subject.event(Event.OnNextClicked)
        turbines.awaitStateItem()

        assertThat(repository.getState().authorizationState?.value).isEqualTo("saved-token-state")
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    @Test
    fun `incoming validates the normalized username that would be saved`() {
        for (lineBreak in listOf("\r", "\n", "\r\n")) {
            // Leave the host missing so only field outcomes, not navigation, are observed.
            val subject = createTestSubject(initialState = State(username = StringInputField("one${lineBreak}two")))
            subject.event(Event.OnNextClicked)
            assertThat(subject.state.value.username.error).isEqualTo(ValidateUsernameError.ContainsLineBreak)

            subject.event(Event.UsernameChanged("${lineBreak}fixture${lineBreak}"))
            subject.event(Event.OnNextClicked)
            assertThat(subject.state.value.username.isValid).isEqualTo(true)
        }
    }

    private companion object {
        fun createTestSubject(
            initialState: State = State(),
            repository: AccountDomainContract.AccountStateRepository = InMemoryAccountStateRepository(),
        ) = IncomingServerSettingsViewModel(
            mode = InteractionMode.Create,
            accountStateRepository = repository,
            initialState = initialState,
        )
    }
}
