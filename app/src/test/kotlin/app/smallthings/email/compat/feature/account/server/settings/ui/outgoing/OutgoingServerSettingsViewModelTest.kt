package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateServerError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePortError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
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

class OutgoingServerSettingsViewModelTest {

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
    fun `should load account setup state when LoadAccountState event is received`() = runMviTest {
        val accountState = AccountState(
            emailAddress = "test@example.com",
            outgoingServerSettings = ServerSettings(
                "smtp",
                "smtp.example.com",
                123,
                ConnectionSecurity.SSL_TLS_REQUIRED,
                AuthType.PLAIN,
                "username",
                "password",
                clientCertificateAlias = null,
                extra = emptyMap(),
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
                    server = StringInputField(value = "smtp.example.com"),
                    security = ConnectionSecurity.SSL_TLS_REQUIRED,
                    port = NumberInputField(value = 123L),
                    authenticationType = AuthType.PLAIN,
                    username = StringInputField(value = "username"),
                    password = StringInputField(value = "password"),
                ),
            )
        }
    }

    @Test
    fun `should change state when ServerChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.ServerChanged("server"),
            expectedState = State(server = StringInputField(value = "server")),
        )
    }

    @Test
    fun `should change security and port when SecurityChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.SecurityChanged(ConnectionSecurity.STARTTLS_REQUIRED),
            expectedState = State(
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = ServerProtocol.Smtp.defaultPort(ConnectionSecurity.STARTTLS_REQUIRED)),
            ),
        )
    }

    @Test
    fun `should change state when PortChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.PortChanged(456L),
            expectedState = State(port = NumberInputField(value = 456L)),
        )
    }

    @Test
    fun `should change state when AuthenticationTypeChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.AuthenticationTypeChanged(AuthType.CRAM_MD5),
            expectedState = State(authenticationType = AuthType.CRAM_MD5),
        )
    }

    @Test
    fun `should change state when UsernameChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.UsernameChanged("username"),
            expectedState = State(username = StringInputField(value = "username")),
        )
    }

    @Test
    fun `should change state when PasswordChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.PasswordChanged("password"),
            expectedState = State(password = StringInputField(value = "password")),
        )
    }

    @Test
    fun `should change state when ClientCertificateChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(State()),
            initialState = State(),
            event = Event.ClientCertificateChanged("clientCertificate"),
            expectedState = State(clientCertificateAlias = "clientCertificate"),
        )
    }

    @Test
    fun `should save state and emit effect NavigateNext when OnNextClicked is received and input valid`() = runMviTest {
        val initialState = State(
            server = StringInputField("smtp.example.test"),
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
                server = StringInputField(value = "smtp.example.test", isValid = true),
                port = NumberInputField(value = 465L, isValid = true),
                authenticationType = AuthType.PLAIN,
                username = StringInputField(value = "fixture-user", isValid = true),
                password = StringInputField(value = "fixture-pass", isValid = true),
            ),
        )

        assertThat(repository.getState()).isEqualTo(
            AccountState(
                outgoingServerSettings = ServerSettings(
                    type = "smtp",
                    host = "smtp.example.test",
                    port = 465,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "fixture-user",
                    password = "fixture-pass",
                    clientCertificateAlias = null,
                    extra = emptyMap(),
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
                server = StringInputField("smtp.example.test"),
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
                    server = StringInputField(value = "smtp.example.test", isValid = true),
                    port = NumberInputField(value = 465L, isValid = true),
                    authenticationType = AuthType.XOAUTH2,
                    username = StringInputField(value = "fixture-user", isValid = true),
                    password = StringInputField(value = "", isValid = true),
                ),
            )

            assertThat(repository.getState()).isEqualTo(
                AccountState(
                    outgoingServerSettings = ServerSettings(
                        type = "smtp",
                        host = "smtp.example.test",
                        port = 465,
                        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                        authenticationType = AuthType.XOAUTH2,
                        username = "fixture-user",
                        password = null,
                        clientCertificateAlias = null,
                        extra = emptyMap(),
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
    fun `invalid SMTP submission exposes every field error without replacing staged settings`() = runMviTest {
        val saved = State(
            server = StringInputField("original.example.test"),
            username = StringInputField("original-user"),
            password = StringInputField("original-pass"),
        ).toServerSettings()
        val staged = AccountState(outgoingServerSettings = saved)
        val repository = InMemoryAccountStateRepository(staged)
        val initialState = State(
            port = NumberInputField(65536L),
        )
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)

        assertThat(repository.getState()).isEqualTo(staged)
        assertThatAndMviTurbinesConsumed(turbines.awaitStateItem(), turbines) {
            isEqualTo(
                initialState.copy(
                    server = StringInputField(error = ValidateServerError.EmptyServer),
                    port = NumberInputField(65536L, error = ValidatePortError.InvalidPort),
                    username = StringInputField(error = ValidateUsernameError.EmptyUsername),
                    password = StringInputField(error = ValidatePasswordError.EmptyPassword),
                ),
            )
        }
    }

    @Test
    fun `no-auth server settings submit with an empty username`() = runMviTest {
        val initialState = State(
            server = StringInputField(value = "smtp.example.org"),
            authenticationType = AuthType.NONE,
        )
        val repository = InMemoryAccountStateRepository()
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)
        turbines.awaitStateItem()

        val settings = checkNotNull(repository.getState().outgoingServerSettings)
        assertThat(settings.authenticationType).isEqualTo(AuthType.NONE)
        assertThat(settings.username).isEqualTo("")
        assertThat(settings.password).isNull()
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    @Test
    fun `switching to no auth clears a previous username error and allows submit`() = runMviTest {
        val initialState = State(
            server = StringInputField(value = "smtp.example.org"),
            password = StringInputField(value = "synthetic-password"),
        )
        val repository = InMemoryAccountStateRepository()
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)
        assertThat(turbines.awaitStateItem().username.error).isEqualTo(ValidateUsernameError.EmptyUsername)
        assertThat(repository.getState().outgoingServerSettings).isNull()

        subject.event(Event.AuthenticationTypeChanged(AuthType.NONE))
        turbines.awaitStateItem()
        subject.event(Event.OnNextClicked)
        assertThat(turbines.awaitStateItem().username.error).isNull()

        val settings = checkNotNull(repository.getState().outgoingServerSettings)
        assertThat(settings.authenticationType).isEqualTo(AuthType.NONE)
        assertThat(settings.username).isEqualTo("")
        assertThat(settings.password).isNull()
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    @Test
    fun passwordWithALineBreakShowsValidationErrorWithoutSavingOrNavigating() = runMviTest {
        val initialState = State(
            server = StringInputField(value = "smtp.example.org"),
            username = StringInputField(value = "synthetic-user"),
            password = StringInputField(value = "synthetic\r\n"),
        )
        val repository = InMemoryAccountStateRepository()
        val testSubject = createTestSubject(
            initialState = initialState,
            repository = repository,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnNextClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitStateItem().password.error,
            turbines = turbines,
        ) {
            isEqualTo(ValidatePasswordError.ContainsLineBreak)
        }
        assertThat(repository.getState().outgoingServerSettings).isNull()
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val initialState = State()
        val testSubject = createTestSubject(initialState)
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnBackClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitEffectItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateBack)
        }
    }

    @Test
    fun `SMTP no-auth discards inactive credentials with line breaks`() = runMviTest {
        val initialState = State(
            server = StringInputField("smtp.example.test"),
            username = StringInputField("one\r\ntwo"),
            password = StringInputField("three\nfour"),
            authenticationType = AuthType.NONE,
        )
        val repository = InMemoryAccountStateRepository()
        val subject = createTestSubject(initialState, repository)
        val turbines = turbinesWithInitialStateCheck(subject, initialState)

        subject.event(Event.OnNextClicked)

        val state = turbines.awaitStateItem()
        assertThat(state.username.isValid && state.password.isValid).isEqualTo(true)
        val saved = checkNotNull(repository.getState().outgoingServerSettings)
        assertThat(saved.username).isEqualTo("")
        assertThat(saved.password).isNull()
        assertThatAndMviTurbinesConsumed(turbines.awaitEffectItem(), turbines) { isEqualTo(Effect.NavigateNext) }
    }

    private companion object {
        fun createTestSubject(
            initialState: State = State(),
            repository: AccountDomainContract.AccountStateRepository = InMemoryAccountStateRepository(),
        ) = OutgoingServerSettingsViewModel(
            mode = InteractionMode.Create,
            accountStateRepository = repository,
            initialState = initialState,
        )
    }
}
