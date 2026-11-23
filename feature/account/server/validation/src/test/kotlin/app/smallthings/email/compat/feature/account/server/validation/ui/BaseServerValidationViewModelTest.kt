package app.smallthings.email.compat.feature.account.server.validation.ui

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.fake.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.server.certificate.data.InMemoryServerCertificateErrorRepository
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Error
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.assertThatAndMviTurbinesConsumed
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck

abstract class BaseServerValidationViewModelTest<T : BaseServerValidationViewModel> {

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
    fun `should update state when LoadAccountStateAndValidate event received and validate`() = runMviTest {
        val accountState = if (isIncomingValidation) {
            AccountState(
                incomingServerSettings = SERVER_SETTINGS,
            )
        } else {
            AccountState(
                outgoingServerSettings = SERVER_SETTINGS,
            )
        }
        val initialState = State(
            serverSettings = null,
            isLoading = true,
            error = Error.ServerError("server error"),
            isSuccess = true,
        )
        val testSubject = createTestSubject(
            accountState = accountState,
            initialState = initialState,
        )

        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        val expectedState = State(
            serverSettings = SERVER_SETTINGS,
            isLoading = false,
            error = null,
            isSuccess = false,
        )

        testSubject.event(Event.LoadAccountStateAndValidate)

        assertThat(turbines.awaitStateItem()).isEqualTo(expectedState)

        val loadingState = expectedState.copy(isLoading = true)

        assertThat(turbines.awaitStateItem()).isEqualTo(loadingState)

        val successState = loadingState.copy(isLoading = false, isSuccess = true)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.stateTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(successState)
        }
    }

    @Test
    fun `should fail when ValidateServerSettings event received and server settings null`() = runMviTest {
        val initialState = State()
        val testSubject = createTestSubject()
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.ValidateServerSettings)

        val errorState = initialState.copy(
            error = Error.UnknownError("Server settings not set"),
        )
        assertThatAndMviTurbinesConsumed(
            actual = turbines.stateTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(errorState)
        }
    }

    @Test
    fun `should validate server settings when ValidateServerSettings event received`() = runMviTest {
        val initialState = State(
            serverSettings = SERVER_SETTINGS,
        )
        val testSubject = createTestSubject(
            serverSettingsValidationResult = ServerSettingsValidationResult.Success,
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.ValidateServerSettings)

        val loadingState = initialState.copy(isLoading = true)
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(loadingState)

        val successState = loadingState.copy(
            isLoading = false,
            isSuccess = true,
        )
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(successState)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateNext)
        }
    }

    @Test
    fun `should set error state when ValidateServerSettings received and check settings failed`() = runMviTest {
        val initialState = State(
            serverSettings = SERVER_SETTINGS,
        )
        val testSubject = createTestSubject(
            serverSettingsValidationResult = ServerSettingsValidationResult.ServerError("server error"),
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.ValidateServerSettings)

        val loadingState = initialState.copy(isLoading = true)
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(loadingState)

        val failureState = loadingState.copy(
            isLoading = false,
            error = Error.ServerError("server error"),
        )
        assertThatAndMviTurbinesConsumed(
            actual = turbines.stateTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(failureState)
        }
    }

    @Test
    fun `should emit effect NavigateNext when ValidateConfig is successful`() = runMviTest {
        val initialState = State(
            serverSettings = SERVER_SETTINGS,
            isSuccess = true,
        )
        val testSubject = createTestSubject(
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.ValidateServerSettings)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateNext)
        }
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val testSubject = createTestSubject()
        val turbines = turbinesWithInitialStateCheck(testSubject, State())

        testSubject.event(Event.OnBackClicked)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateBack)
        }
    }

    @Test
    fun `should clear error and trigger check settings when OnRetryClicked event received`() = runMviTest {
        val initialState = State(
            serverSettings = SERVER_SETTINGS,
            error = Error.ServerError("server error"),
        )
        var checkSettingsCalled = false

        val testSubject = createTestSubject(
            validateServerSettings = {
                delay(50)
                checkSettingsCalled = true
                ServerSettingsValidationResult.Success
            },
            accountStateRepository = InMemoryAccountStateRepository(),
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnRetryClicked)

        val stateWithoutError = initialState.copy(error = null)
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(stateWithoutError)

        val loadingState = stateWithoutError.copy(isLoading = true)
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(loadingState)

        val successState = loadingState.copy(isLoading = false, isSuccess = true)
        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(successState)
        assertThat(checkSettingsCalled).isTrue()

        assertThatAndMviTurbinesConsumed(
            actual = turbines.effectTurbine.awaitItem(),
            turbines = turbines,
        ) {
            isEqualTo(Effect.NavigateNext)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `native validation completion waits for started owner and is acknowledged once`() = runTest {
        val testSubject = createTestSubject(initialState = State(serverSettings = SERVER_SETTINGS))
        val delivered = mutableListOf<Effect>()
        val firstOwner = NativeEffectOwner()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            firstOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                testSubject.collectEffects { delivered += it }
            }
        }

        testSubject.event(Event.ValidateServerSettings)
        advanceUntilIdle()
        assertThat(delivered).isEqualTo(emptyList<Effect>())

        firstOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
        runCurrent()
        val resumedOwner = NativeEffectOwner()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            resumedOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                testSubject.collectEffects { delivered += it }
            }
        }
        resumedOwner.lifecycle.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertThat(delivered).isEqualTo(listOf(Effect.NavigateNext))
        resumedOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
        runCurrent()

        val replacementOwner = NativeEffectOwner()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            replacementOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                testSubject.collectEffects { delivered += it }
            }
        }
        replacementOwner.lifecycle.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertThat(delivered).isEqualTo(listOf(Effect.NavigateNext))
        replacementOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `back rejects a validator result that finishes after cancellation`() = runTest {
        val testSubject = createTestSubject(
            accountStateRepository = InMemoryAccountStateRepository(),
            validateServerSettings = {
                withContext(NonCancellable) {
                    delay(50)
                    ServerSettingsValidationResult.Success
                }
            },
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = State(serverSettings = SERVER_SETTINGS),
        )
        val delivered = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            testSubject.collectEffects { delivered += it }
        }
        testSubject.event(Event.ValidateServerSettings)
        runCurrent()
        testSubject.event(Event.OnBackClicked)
        advanceUntilIdle()
        assertThat(delivered).isEqualTo(listOf(Effect.NavigateBack))
        assertThat(testSubject.state.value.isSuccess).isEqualTo(false)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `eager native authorization render sees initialized OAuth account identity`() = runTest {
        val oauthState = MutableStateFlow(AccountOAuthContract.State())
        val oauthViewModel = object : AccountOAuthContract.ViewModel {
            override val state = oauthState
            override val effect = MutableSharedFlow<AccountOAuthContract.Effect>()
            override fun event(event: AccountOAuthContract.Event) = Unit
            override fun initState(state: AccountOAuthContract.State) { oauthState.value = state }
        }
        val settings = SERVER_SETTINGS.copy(authenticationType = AuthType.XOAUTH2)
        val initialState = State(serverSettings = settings, emailAddress = "preview@example.invalid")
        val testSubject = createTestSubject(
            accountStateRepository = InMemoryAccountStateRepository(),
            validateServerSettings = { error("Validation must wait for authorization") },
            authorizationStateRepository = { false },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = oauthViewModel,
            initialState = initialState,
        )
        val identityAtRender = mutableListOf<AccountOAuthContract.State>()
        // Model the native renderer's immediate subscription rather than scheduled recomposition.
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
            testSubject.state.collect { state ->
                if (state.needsAuthorization) identityAtRender += oauthViewModel.state.value
            }
        }

        testSubject.event(Event.ValidateServerSettings)

        assertThat(identityAtRender).isEqualTo(listOf(AccountOAuthContract.State(
            hostname = settings.host,
            emailAddress = "preview@example.invalid",
        )))
    }

    private class NativeEffectOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
        }
    }

    abstract fun createTestSubject(
        serverSettingsValidationResult: ServerSettingsValidationResult = ServerSettingsValidationResult.Success,
        accountState: AccountState = AccountState(),
        initialState: State = State(),
    ): T

    abstract fun createTestSubject(
        accountStateRepository: AccountDomainContract.AccountStateRepository,
        validateServerSettings: ServerValidationDomainContract.UseCase.ValidateServerSettings,
        authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
        certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
        oAuthViewModel: AccountOAuthContract.ViewModel,
        initialState: State,
    ): T

    abstract val isIncomingValidation: Boolean

    protected companion object {
        val SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
        )
    }
}
