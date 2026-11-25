package app.smallthings.email.compat.feature.account.server.validation.ui

import androidx.lifecycle.Lifecycle
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.feature.account.AccountIdFactory
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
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
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.assertFailsWith
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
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
            isInstanceOf<Effect.NavigateNext>()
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
            isInstanceOf<Effect.NavigateNext>()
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
            isInstanceOf<Effect.NavigateNext>()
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
        assertThat(delivered.single()).isInstanceOf<Effect.NavigateNext>()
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
        assertThat(delivered.single()).isInstanceOf<Effect.NavigateNext>()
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
            override val attemptId = "eager-render-attempt"
            override fun invalidate() = Unit
            override val state = oauthState
            override val effect = MutableSharedFlow<AccountOAuthContract.Effect>()
            override fun event(event: AccountOAuthContract.Event) = Unit
            override fun initState(state: AccountOAuthContract.State) { oauthState.value = state }
        }
        val settings = SERVER_SETTINGS.copy(authenticationType = AuthType.XOAUTH2)
        val initialState = State(serverSettings = settings, emailAddress = "preview@example.invalid")
        val testSubject = createTestSubject(
            accountStateRepository = InMemoryAccountStateRepository(
                AccountState(
                    emailAddress = "preview@example.invalid",
                    incomingServerSettings = settings.takeIf { isIncomingValidation },
                    outgoingServerSettings = settings.takeUnless { isIncomingValidation },
                ),
            ),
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

    @Test
    fun `same endpoint replacement cannot supply authorization to an older validation worker`() = runTest {
        val settings = SERVER_SETTINGS.copy(authenticationType = AuthType.XOAUTH2)
        val original = oauthAccount(settings, "first-authorization")
        val repository = InMemoryAccountStateRepository(original)
        val started = CompletableDeferred<AuthStateStorage>()
        val finish = CompletableDeferred<Unit>()
        val validator = object : ServerValidationDomainContract.UseCase.ValidateServerSettings {
            override suspend fun execute(settings: ServerSettings): ServerSettingsValidationResult =
                error("Expected operation-bound storage")

            override suspend fun execute(
                settings: ServerSettings,
                authStateStorage: AuthStateStorage?,
            ): ServerSettingsValidationResult {
                started.complete(checkNotNull(authStateStorage))
                finish.await()
                return ServerSettingsValidationResult.Success
            }
        }
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateServerSettings = validator,
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = State(serverSettings = settings),
        )
        subject.event(Event.ValidateServerSettings)
        val operation = started.await()
        assertThat(operation.getAuthorizationState()).isEqualTo("first-authorization")
        assertThat(operation.updateAuthorizationStateIfUnchanged("first-authorization", "refreshed")).isTrue()

        val replacement = original.copy(authorizationState = AuthorizationState("other-authorization"))
        repository.setState(replacement)
        assertFailsWith<IOException> { operation.getAuthorizationState() }
        assertThat(operation.updateAuthorizationStateIfUnchanged("refreshed", "stale-refresh")).isEqualTo(false)
        assertFailsWith<IOException> { operation.updateAuthorizationState("stale-refresh") }
        finish.complete(Unit)
        advanceUntilIdle()

        assertThat(repository.getState()).isEqualTo(replacement)
        assertThat(subject.state.value.isSuccess).isEqualTo(false)
        assertThat(subject.state.value.error is Error.UnknownError).isTrue()
    }

    @Test
    fun `late browser authorization cannot overwrite a replaced staging operation`() = runTest {
        val settings = SERVER_SETTINGS.copy(authenticationType = AuthType.XOAUTH2)
        val original = oauthAccount(settings, null)
        val repository = InMemoryAccountStateRepository(original)
        val oauth = object : AccountOAuthContract.ViewModel by FakeAccountOAuthViewModel() {
            override val attemptId = "old-browser"
        }
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateServerSettings = { error("Stale authorization must not validate") },
            authorizationStateRepository = { false },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = oauth,
            initialState = State(serverSettings = settings),
        )
        subject.event(Event.ValidateServerSettings)
        assertThat(subject.state.value.needsAuthorization).isTrue()

        val replacement = original.copy(authorizationState = AuthorizationState("replacement"))
        repository.setState(replacement)
        subject.event(Event.OnOAuthResult(OAuthResult.Success(AuthorizationState("stale-browser"), oauth.attemptId)))
        advanceUntilIdle()

        assertThat(repository.getState()).isEqualTo(replacement)
        assertThat(subject.state.value.error is Error.UnknownError).isTrue()
    }


    @Test
    fun `queued validation navigation rejects replacement before UI collection`() = runTest {
        for (authenticationType in listOf(AuthType.XOAUTH2, AuthType.PLAIN)) {
            assertQueuedNavigationRejectsReplacement(authenticationType)
        }
    }

    @Test
    fun `stage replaced during initial binding never starts a plain validation`() = runTest {
        val original = oauthAccount(SERVER_SETTINGS, null)
        val staged = InMemoryAccountStateRepository(original)
        val repository = object : AccountDomainContract.AccountStateRepository by staged {
            override fun bindServerOperation(expected: AccountState): AccountDomainContract.ServerOperation? {
                staged.setState(expected.copy(emailAddress = "replacement@example.invalid"))
                return staged.bindServerOperation(expected)
            }
        }
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateServerSettings = { error("Retired stage must not call transport") },
            authorizationStateRepository = { error("Plain validation does not use OAuth") },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = State(serverSettings = SERVER_SETTINGS),
        )

        subject.event(Event.ValidateServerSettings)
        advanceUntilIdle()
        assertThat(subject.state.value.error is Error.UnknownError).isTrue()
    }

    private suspend fun kotlinx.coroutines.test.TestScope.assertQueuedNavigationRejectsReplacement(
        authenticationType: AuthType,
    ) {
        val settings = SERVER_SETTINGS.copy(authenticationType = authenticationType)
        val original = oauthAccount(settings, "initial")
        val repository = InMemoryAccountStateRepository(original)
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateServerSettings = { ServerSettingsValidationResult.Success },
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = State(serverSettings = settings),
        )
        subject.event(Event.ValidateServerSettings)
        advanceUntilIdle()
        assertThat(subject.state.value.isSuccess).isTrue()

        val replacement = original.copy(authorizationState = AuthorizationState("replacement"))
        repository.setState(replacement)
        val received = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            subject.collectEffects { received += it }
        }

        assertThat(received).isEqualTo(emptyList<Effect>())
        assertThat(subject.state.value.error is Error.UnknownError).isTrue()
        assertThat(repository.getState()).isEqualTo(replacement)
    }

    @Test
    fun `retired queued next cannot consume newer admission around back`() = runTest {
        val settings = SERVER_SETTINGS.copy(authenticationType = AuthType.PLAIN)
        val original = oauthAccount(settings, null)
        val repository = InMemoryAccountStateRepository(original)
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateServerSettings = { ServerSettingsValidationResult.Success },
            authorizationStateRepository = { error("Plain validation does not authorize") },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = State(serverSettings = settings),
        )

        subject.event(Event.ValidateServerSettings)
        advanceUntilIdle()
        assertThat(subject.state.value.isSuccess).isTrue()
        subject.event(Event.OnBackClicked)
        subject.event(Event.OnNextClicked)
        val received = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            subject.collectEffects { received += it }
        }

        assertThat(received.size).isEqualTo(2)
        assertThat(received.first()).isEqualTo(Effect.NavigateBack)
        assertThat(received.last()).isInstanceOf<Effect.NavigateNext>()
    }

    private fun oauthAccount(settings: ServerSettings, authorization: String?): AccountState =
        AccountState(
            emailAddress = "staging@example.invalid",
            incomingServerSettings = settings.takeIf { isIncomingValidation },
            outgoingServerSettings = settings.takeUnless { isIncomingValidation },
            authorizationState = authorization?.let(::AuthorizationState),
        )

    @Test
    fun `mailbox privacy suppresses only validation IMAP identification and preserves editable settings`() = runTest {
        for (protocol in listOf("imap", "pop3", "smtp")) {
            for (hidden in listOf(false, true)) {
                for (rawPreference in listOf(null, "false", "true")) {
                    val extras = buildMap<String, String?> {
                        put("unrelated", "preserved")
                        if (rawPreference != null) put("sendClientInfo", rawPreference)
                    }
                    val settings = SERVER_SETTINGS.copy(type = protocol, extra = extras)
                    val accountState = AccountState(
                        id = AccountIdFactory.of("00000000-0000-0000-0000-000000000001"),
                        incomingServerSettings = settings,
                        outgoingServerSettings = settings,
                        isHideUserAgent = hidden,
                    )
                    val repository = InMemoryAccountStateRepository(state = accountState)
                    val probes = mutableListOf<ServerSettings>()
                    val testSubject = createTestSubject(
                        accountStateRepository = repository,
                        accountStateLoader = AccountCommonExternalContract.AccountStateLoader { accountState },
                        validateServerSettings = { captured ->
                            probes += captured
                            ServerSettingsValidationResult.ServerError("retryable")
                        },
                        authorizationStateRepository = { true },
                        certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
                        oAuthViewModel = FakeAccountOAuthViewModel(),
                        initialState = State(serverSettings = settings),
                    )

                    testSubject.event(Event.ValidateServerSettings)
                    testSubject.event(Event.OnRetryClicked)

                    val expected = if (hidden && protocol == "imap") {
                        settings.copy(extra = extras + ("sendClientInfo" to "false"))
                    } else {
                        settings
                    }
                    assertThat(probes).isEqualTo(listOf(expected, expected))
                    assertThat(testSubject.state.value.serverSettings).isEqualTo(settings)
                    assertThat(repository.getState()).isEqualTo(accountState)
                }
            }
        }
    }

    @Test
    fun `validation refreshes persisted mailbox privacy on every retry`() = runTest {
        val id = AccountIdFactory.of("00000000-0000-0000-0000-000000000001")
        val stale = AccountState(id = id, isHideUserAgent = false)
        var current = stale.copy(isHideUserAgent = true)
        val probes = mutableListOf<ServerSettings>()
        val loadedIds = mutableListOf<app.smallthings.email.feature.account.AccountId>()
        val settings = SERVER_SETTINGS.copy(extra = mapOf("sendClientInfo" to "true"))
        val subject = privacyTestSubject(stale, settings, AccountCommonExternalContract.AccountStateLoader {
            loadedIds += it
            current
        }, probes)

        subject.event(Event.ValidateServerSettings)
        current = current.copy(isHideUserAgent = false)
        subject.event(Event.OnRetryClicked)

        assertThat(loadedIds).isEqualTo(listOf(id, id))
        assertThat(probes.map { it.extra["sendClientInfo"] }).isEqualTo(listOf("false", "true"))
        assertThat(subject.state.value.serverSettings).isEqualTo(settings)
    }

    @Test
    fun `failed or missing privacy lookup suppresses identification and still validates`() = runTest {
        val id = AccountIdFactory.of("00000000-0000-0000-0000-000000000001")
        for (throws in listOf(false, true)) {
            val probes = mutableListOf<ServerSettings>()
            val settings = SERVER_SETTINGS.copy(extra = mapOf("sendClientInfo" to "true"))
            val subject = privacyTestSubject(AccountState(id = id), settings, AccountCommonExternalContract.AccountStateLoader {
                if (throws) error("storage unavailable")
                null
            }, probes)

            subject.event(Event.ValidateServerSettings)

            assertThat(probes).isEqualTo(listOf(settings.copy(extra = mapOf("sendClientInfo" to "false"))))
            assertThat(subject.state.value.serverSettings).isEqualTo(settings)
        }
    }

    @Test
    fun `new mailbox validation does not look up another account privacy`() = runTest {
        val probes = mutableListOf<ServerSettings>()
        val subject = privacyTestSubject(AccountState(), SERVER_SETTINGS, AccountCommonExternalContract.AccountStateLoader {
            error("New accounts have no persisted privacy to load")
        }, probes)

        subject.event(Event.ValidateServerSettings)

        assertThat(probes).isEqualTo(listOf(SERVER_SETTINGS))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `leaving while privacy lookup is suspended prevents transport probe`() = runTest {
        val id = AccountIdFactory.of("00000000-0000-0000-0000-000000000001")
        val response = kotlinx.coroutines.CompletableDeferred<AccountState>()
        val probes = mutableListOf<ServerSettings>()
        val subject = privacyTestSubject(AccountState(id = id), SERVER_SETTINGS, AccountCommonExternalContract.AccountStateLoader {
            withContext(NonCancellable) { response.await() }
        }, probes)

        subject.event(Event.ValidateServerSettings)
        runCurrent()
        subject.event(Event.OnBackClicked)
        response.complete(AccountState(id = id, isHideUserAgent = false))
        advanceUntilIdle()

        assertThat(probes).isEqualTo(emptyList())
    }

    private fun privacyTestSubject(
        accountState: AccountState,
        settings: ServerSettings,
        loader: AccountCommonExternalContract.AccountStateLoader,
        probes: MutableList<ServerSettings>,
    ): T = createTestSubject(
        accountStateRepository = InMemoryAccountStateRepository(state = accountState),
        accountStateLoader = loader,
        validateServerSettings = {
            probes += it
            ServerSettingsValidationResult.ServerError("retryable")
        },
        authorizationStateRepository = { true },
        certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
        oAuthViewModel = FakeAccountOAuthViewModel(),
        initialState = State(serverSettings = settings),
    )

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
        accountStateLoader: AccountCommonExternalContract.AccountStateLoader = AccountCommonExternalContract.AccountStateLoader { null },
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
