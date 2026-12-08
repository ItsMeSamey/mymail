package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.oauth.ui.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.setup.domain.entity.AutoDiscoverySettingsFixture
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateConfigurationApproval.ValidateConfigurationApprovalError.ApprovalRequired
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.AutoDiscoveryUiResult
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Error
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import app.smallthings.email.core.common.mail.AccountMailboxError
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.assertThatAndMviTurbinesConsumed
import app.smallthings.email.core.android.testing.mvi.advanceUntilIdle
import app.smallthings.email.core.android.testing.mvi.eventStateTest
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.core.validation.input.BooleanInputField
import app.smallthings.email.core.validation.input.StringInputField

class AccountAutoDiscoveryViewModelTest {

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
    fun `should reset state when EmailAddressChanged event is received`() = runMviTest {
        val initialState = State(
            configStep = ConfigStep.PASSWORD,
            emailAddress = StringInputField(value = "email"),
            password = StringInputField(value = "password"),
        )
        val testSubject = createTestSubject(initialState)

        eventStateTest(
            viewModel = testSubject,
            initialState = initialState,
            event = Event.EmailAddressChanged("email"),
            expectedState = State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(value = "email"),
                password = StringInputField(),
            ),
        )
    }

    @Test
    fun `should change state when PasswordChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(),
            initialState = State(),
            event = Event.PasswordChanged("password"),
            expectedState = State(
                password = StringInputField(value = "password"),
            ),
        )
    }

    @Test
    fun `should change state when ResultApprovalChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = createTestSubject(),
            initialState = State(),
            event = Event.ResultApprovalChanged(true),
            expectedState = State(
                configurationApproved = BooleanInputField(value = true),
            ),
        )
    }

    @Test
    fun `should change state to password when OnNextClicked event is received, input valid and discovery loaded`() =
        runMviTest {
            val autoDiscoverySettings = AutoDiscoverySettingsFixture.settings
            val initialState = State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(value = "user@example.test"),
            )
            val testSubject = AccountAutoDiscoveryViewModel(
                getAutoDiscovery = {
                    delay(50)
                    autoDiscoverySettings
                },
                oAuthViewModel = FakeAccountOAuthViewModel(),
                accountStateRepository = InMemoryAccountStateRepository(),
                initialState = initialState,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.OnNextClicked)

            val validatedState = initialState.copy(
                emailAddress = StringInputField(
                    value = "user@example.test",
                    error = null,
                    isValid = true,
                ),
            )
            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(validatedState)

            val loadingState = validatedState.copy(
                isLoading = true,
            )
            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(loadingState)

            val successState = validatedState.copy(
                autoDiscoverySettings = autoDiscoverySettings,
                configStep = ConfigStep.PASSWORD,
                isLoading = false,
            )
            assertThatAndMviTurbinesConsumed(
                actual = turbines.stateTurbine.awaitItem(),
                turbines = turbines,
            ) {
                isEqualTo(successState)
            }
        }

    @Test
    fun `should not change state when OnNextClicked event is received, input valid but discovery failed`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(value = "user@example.test"),
            )
            val discoveryError = Exception("discovery error")
            val testSubject = AccountAutoDiscoveryViewModel(
                getAutoDiscovery = {
                    delay(50)
                    AutoDiscoveryResult.UnexpectedException(discoveryError)
                },
                oAuthViewModel = FakeAccountOAuthViewModel(),
                accountStateRepository = InMemoryAccountStateRepository(),
                initialState = initialState,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.OnNextClicked)

            val validatedState = initialState.copy(
                emailAddress = StringInputField(
                    value = "user@example.test",
                    error = null,
                    isValid = true,
                ),
            )
            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(validatedState)

            val loadingState = validatedState.copy(
                isLoading = true,
            )
            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(loadingState)

            val failureState = validatedState.copy(
                isLoading = false,
                error = Error.UnknownError,
            )
            assertThatAndMviTurbinesConsumed(
                actual = turbines.stateTurbine.awaitItem(),
                turbines = turbines,
            ) {
                isEqualTo(failureState)
            }
        }

    @Test
    fun `manual setup after a discovery error opens server configuration directly`() = runMviTest {
        val initial = State(emailAddress = StringInputField(value = "user@example.test"), error = Error.NetworkError)
        val subject = createTestSubject(initial)
        val turbines = turbinesWithInitialStateCheck(subject, initial)

        subject.event(Event.OnNextClicked)
        assertThat(subject.state.value).isEqualTo(initial)
        subject.event(Event.OnEditConfigurationClicked)

        assertThatAndMviTurbinesConsumed(turbines.effectTurbine.awaitItem(), turbines) {
            isEqualTo(Effect.NavigateNext(
                configurationGeneration = subject.configurationGeneration,
                result = AutoDiscoveryUiResult(isAutomaticConfig = false, incomingProtocolType = null),
            ))
        }
    }

    @Test
    fun `editing an address after discovery fails clears the error`() = runMviTest {
        val initial = State(emailAddress = StringInputField(value = "old@example.test"), error = Error.UnknownError)
        eventStateTest(
            viewModel = createTestSubject(initial),
            initialState = initial,
            event = Event.EmailAddressChanged("new@example.test"),
            expectedState = State(emailAddress = StringInputField(value = "new@example.test")),
        )
    }

    @Test
    fun `OAuth discovery owns Next visibility until the address changes`() = runMviTest {
        val defaults = AutoDiscoverySettingsFixture.settings
        val incoming = defaults.incomingServerSettings as ImapServerSettings
        val oauth = FakeAccountOAuthViewModel()
        val address = "setup@example.test"
        val subject = AccountAutoDiscoveryViewModel(
            getAutoDiscovery = {
                defaults.copy(incomingServerSettings = incoming.copy(authenticationTypes = listOf(AuthenticationType.OAuth2)))
            },
            oAuthViewModel = oauth,
            accountStateRepository = InMemoryAccountStateRepository(),
            initialState = State(emailAddress = StringInputField(value = address)),
        )

        subject.event(Event.OnNextClicked)
        advanceUntilIdle()
        val waiting = subject.state.value
        assertThat(waiting.configStep).isEqualTo(ConfigStep.OAUTH)
        assertThat(waiting.isNextButtonVisible).isEqualTo(false)
        assertThat(oauth.state.value.emailAddress).isEqualTo(address)
        subject.event(Event.OnNextClicked)
        assertThat(subject.state.value).isEqualTo(waiting)

        subject.event(Event.EmailAddressChanged("another@example.test"))
        assertThat(subject.state.value.configStep).isEqualTo(ConfigStep.EMAIL_ADDRESS)
        assertThat(subject.state.value.isNextButtonVisible).isEqualTo(true)
    }

    @Test
    fun `retrying discovery keeps the address and presents recovered settings`() = runMviTest {
        val initial = State(emailAddress = StringInputField(value = "user@example.test"), error = Error.NetworkError)
        val settings = AutoDiscoverySettingsFixture.settings
        val subject = AccountAutoDiscoveryViewModel(
            getAutoDiscovery = { address ->
                assertThat(address).isEqualTo(initial.emailAddress.value)
                settings
            },
            oAuthViewModel = FakeAccountOAuthViewModel(),
            accountStateRepository = InMemoryAccountStateRepository(),
            initialState = initial,
        )

        subject.event(Event.OnRetryClicked)

        assertThat(subject.state.value).isEqualTo(initial.copy(
            error = null, autoDiscoverySettings = settings, configStep = ConfigStep.PASSWORD,
        ))
    }

    @Test
    fun `should not change config step to password when OnNextClicked event is received and input invalid`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(value = "invalid email"),
            )
            val testSubject = AccountAutoDiscoveryViewModel(
                getAutoDiscovery = { error("Discovery must not run with an invalid account address") },
                oAuthViewModel = FakeAccountOAuthViewModel(),
                accountStateRepository = InMemoryAccountStateRepository(),
                initialState = initialState,
            )

            eventStateTest(
                viewModel = testSubject,
                initialState = initialState,
                event = Event.OnNextClicked,
                expectedState = State(
                    configStep = ConfigStep.EMAIL_ADDRESS,
                    emailAddress = StringInputField(
                        value = "invalid email",
                        error = AccountMailboxError.Invalid,
                        isValid = false,
                    ),
                ),
            )
        }

    @Test
    fun `should save state and emit NavigateNext when OnNextClicked received in password step with valid input`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.PASSWORD,
                emailAddress = StringInputField(value = "user@example.test"),
                password = StringInputField(value = "password"),
            )
            val repository = InMemoryAccountStateRepository()
            val testSubject = createTestSubject(
                initialState = initialState,
                repository = repository,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.OnNextClicked)

            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(
                State(
                    configStep = ConfigStep.PASSWORD,
                    emailAddress = StringInputField(
                        value = "user@example.test",
                        error = null,
                        isValid = true,
                    ),
                    password = StringInputField(
                        value = "password",
                        error = null,
                        isValid = true,
                    ),
                    configurationApproved = BooleanInputField(
                        value = null,
                        error = null,
                        isValid = true,
                    ),
                ),
            )

            assertThatAndMviTurbinesConsumed(
                actual = turbines.effectTurbine.awaitItem(),
                turbines = turbines,
            ) {
                isEqualTo(
                    Effect.NavigateNext(
                    configurationGeneration = testSubject.configurationGeneration,
                        result = AutoDiscoveryUiResult(
                            isAutomaticConfig = false,
                            incomingProtocolType = null,
                        ),
                    ),
                )
            }

            assertThat(repository.getState()).isEqualTo(
                AccountState(
                    emailAddress = "user@example.test",
                    incomingServerSettings = null,
                    outgoingServerSettings = null,
                    authorizationState = null,
                    displayOptions = null,
                    syncOptions = null,
                ),
            )
        }

    @Test
    fun `should not emit NavigateNext when OnNextClicked received in password step with invalid input`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.PASSWORD,
                emailAddress = StringInputField(value = "user@example.test"),
                password = StringInputField(value = "line\nbreak"),
            )
            val viewModel = AccountAutoDiscoveryViewModel(
                getAutoDiscovery = { AutoDiscoveryResult.NoUsableSettingsFound },
                oAuthViewModel = FakeAccountOAuthViewModel(),
                accountStateRepository = InMemoryAccountStateRepository(),
                initialState = initialState,
            )
            val turbines = turbinesWithInitialStateCheck(viewModel, initialState)

            viewModel.event(Event.OnNextClicked)

            assertThatAndMviTurbinesConsumed(
                actual = turbines.stateTurbine.awaitItem(),
                turbines = turbines,
            ) {
                isEqualTo(
                    State(
                        configStep = ConfigStep.PASSWORD,
                        emailAddress = StringInputField(
                            value = "user@example.test",
                            error = null,
                            isValid = true,
                        ),
                        password = StringInputField(
                            value = "line\nbreak",
                            error = ValidatePasswordError.ContainsLineBreak,
                            isValid = false,
                        ),
                        configurationApproved = BooleanInputField(
                            value = null,
                            error = null,
                            isValid = true,
                        ),
                    ),
                )
            }
        }

    @Test
    fun `password submission waits for approval of an untrusted discovered configuration`() = runMviTest {
        val initial = State(
            configStep = ConfigStep.PASSWORD,
            emailAddress = StringInputField(value = "user@example.test"),
            password = StringInputField(value = "fixture password"),
            autoDiscoverySettings = AutoDiscoverySettingsFixture.settings.copy(isTrusted = false),
        )
        val repo = InMemoryAccountStateRepository()
        val subject = createTestSubject(initial, repo)

        subject.event(Event.OnNextClicked)
        assertThat(subject.state.value.emailAddress.isValid).isEqualTo(true)
        assertThat(subject.state.value.password.isValid).isEqualTo(true)
        assertThat(subject.state.value.configurationApproved.error).isEqualTo(ApprovalRequired)
        assertThat(repo.getState()).isEqualTo(AccountState())

        subject.event(Event.ResultApprovalChanged(true))
        subject.event(Event.OnNextClicked)
        assertThat(subject.state.value.configurationApproved.isValid).isEqualTo(true)
        assertThat(repo.getState().emailAddress).isEqualTo(initial.emailAddress.value)
    }

    @Test
    fun `Back during lookup returns to the entered address and Next can start a new lookup`() = runMviTest {
        val initial = State(emailAddress = StringInputField(value = "user@example.test", isValid = true))
        val subject = createTestSubject(initial)
        val turbines = turbinesWithInitialStateCheck(subject, initial)

        subject.event(Event.OnNextClicked)
        assertThat(turbines.awaitStateItem()).isEqualTo(initial.copy(isLoading = true))
        subject.event(Event.OnBackClicked)
        advanceUntilIdle()
        assertThatAndMviTurbinesConsumed(turbines.awaitStateItem(), turbines) { isEqualTo(initial) }

        subject.event(Event.OnNextClicked)
        assertThat(turbines.awaitStateItem()).isEqualTo(initial.copy(isLoading = true))
        assertThatAndMviTurbinesConsumed(turbines.awaitStateItem(), turbines) {
            isEqualTo(initial.copy(configStep = ConfigStep.MANUAL_SETUP))
        }
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event is received`() = runMviTest {
        val testSubject = createTestSubject()
        val turbines = turbinesWithInitialStateCheck(testSubject, State())

        testSubject.event(Event.OnBackClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateBack(testSubject.configurationGeneration))
        }
    }

    @Test
    fun `should change config step to email address when OnBackClicked event is received in password config step`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.PASSWORD,
                emailAddress = StringInputField(value = "email"),
                password = StringInputField(value = "password"),
            )
            val testSubject = createTestSubject(initialState)
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.OnBackClicked)

            assertThatAndMviTurbinesConsumed(
                actual = turbines.stateTurbine.awaitItem(),
                turbines = turbines,
            ) {
                isEqualTo(
                    State(
                        configStep = ConfigStep.EMAIL_ADDRESS,
                        emailAddress = StringInputField(value = "email"),
                    ),
                )
            }
        }

    @Test
    fun `should reset error state when OnBackClicked event received when having error and in email address step`() =
        runMviTest {
            val initialState = State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(
                    value = "email",
                    isValid = true,
                ),
                error = Error.UnknownError,
            )
            val testSubject = createTestSubject(initialState)

            eventStateTest(
                viewModel = testSubject,
                initialState = initialState,
                event = Event.OnBackClicked,
                expectedState = State(
                    configStep = ConfigStep.EMAIL_ADDRESS,
                    emailAddress = StringInputField(
                        value = "email",
                        isValid = true,
                    ),
                    error = null,
                ),
            )
        }

    @Test
    fun `should emit NavigateNext effect when OnEditConfigurationClicked event is received`() = runMviTest {
        val initialState = State(
            autoDiscoverySettings = AutoDiscoverySettingsFixture.settings,
        )
        val testSubject = createTestSubject()
        testSubject.initState(initialState)
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnEditConfigurationClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(
                Effect.NavigateNext(
                    configurationGeneration = testSubject.configurationGeneration,
                    result = AutoDiscoveryUiResult(
                        isAutomaticConfig = false,
                        incomingProtocolType = IncomingProtocolType.IMAP,
                    ),
                ),
            )
        }
    }

    private companion object {
        fun createTestSubject(
            initialState: State = State(),
            repository: AccountDomainContract.AccountStateRepository = InMemoryAccountStateRepository(),
        ): AccountAutoDiscoveryViewModel {
            return AccountAutoDiscoveryViewModel(
                getAutoDiscovery = {
                    delay(50)
                    AutoDiscoveryResult.NoUsableSettingsFound
                },
                accountStateRepository = repository,
                oAuthViewModel = FakeAccountOAuthViewModel(),
                initialState = initialState,
            )
        }
    }
}
