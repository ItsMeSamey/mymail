package app.smallthings.email.compat.feature.account.server.validation.ui

import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.fake.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.server.certificate.data.InMemoryServerCertificateErrorRepository
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Error
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class IncomingServerValidationViewModelTest : BaseServerValidationViewModelTest<IncomingServerValidationViewModel>() {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a preflight checked input cannot be replaced before the page starts or retries`() = runTest {
        val checked = AccountState(
            id = AccountIdFactory.create(),
            emailAddress = "synthetic@example.invalid",
            incomingServerSettings = SERVER_SETTINGS.copy(type = "imap", host = "original.example.invalid"),
        )
        val repository = InMemoryAccountStateRepository(state = checked)
        val probes = mutableListOf<ServerSettings>()
        val oauthStarts = mutableListOf<AccountOAuthContract.State>()
        val oauth = object : AccountOAuthContract.ViewModel by FakeAccountOAuthViewModel() {
            override fun initState(state: AccountOAuthContract.State) {
                oauthStarts.add(state)
            }
        }
        val viewModel = IncomingServerValidationViewModel(
            accountStateRepository = repository,
            accountStateLoader = { checked },
            validateServerSettings = {
                probes.add(it)
                ServerSettingsValidationResult.Success
            },
            authorizationStateRepository = { false },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = oauth,
            checkedIncomingEdit = checked,
        )

        val replaced = checkNotNull(checked.incomingServerSettings).copy(
            host = "replacement.example.invalid", authenticationType = AuthType.XOAUTH2,
        )
        repository.setIncomingServerSettings(replaced)
        viewModel.event(Event.LoadAccountStateAndValidate)
        viewModel.event(Event.OnRetryClicked)
        runCurrent()

        assertThat(probes).isEmpty()
        assertThat(oauthStarts).isEmpty()
        assertThat(viewModel.state.value.serverSettings).isEqualTo(checked.incomingServerSettings)
        assertThat(viewModel.state.value.error).isInstanceOf<Error.UnknownError>()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a changed input during privacy lookup cannot reach the validator`() = runTest {
        val checked = AccountState(
            id = AccountIdFactory.create(),
            emailAddress = "synthetic@example.invalid",
            incomingServerSettings = SERVER_SETTINGS.copy(type = "imap", authenticationType = AuthType.PLAIN),
        )
        val repository = InMemoryAccountStateRepository(state = checked)
        val enteredPrivacyLookup = CompletableDeferred<Unit>()
        val releasePrivacyLookup = CompletableDeferred<Unit>()
        val probes = mutableListOf<ServerSettings>()
        val viewModel = IncomingServerValidationViewModel(
            accountStateRepository = repository,
            accountStateLoader = {
                enteredPrivacyLookup.complete(Unit)
                releasePrivacyLookup.await()
                checked
            },
            validateServerSettings = {
                probes.add(it)
                ServerSettingsValidationResult.Success
            },
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            checkedIncomingEdit = checked,
        )

        viewModel.event(Event.LoadAccountStateAndValidate)
        enteredPrivacyLookup.await()
        repository.setIncomingServerSettings(checkNotNull(checked.incomingServerSettings).copy(
            host = "replacement.example.invalid",
        ))
        releasePrivacyLookup.complete(Unit)
        runCurrent()

        assertThat(probes).isEmpty()
        assertThat(viewModel.state.value.error).isInstanceOf<Error.UnknownError>()
    }

    @Test
    fun `should set isIncoming to true`() {
        val testSubject = createTestSubject(
            serverSettingsValidationResult = ServerSettingsValidationResult.Success,
            accountState = AccountState(
                incomingServerSettings = SERVER_SETTINGS,
            ),
            initialState = State(
                serverSettings = null,
                isLoading = true,
                error = Error.ServerError("server error"),
                isSuccess = true,
            ),
        )

        assertThat(testSubject.isIncomingValidation).isTrue()
    }

    override fun createTestSubject(
        serverSettingsValidationResult: ServerSettingsValidationResult,
        accountState: AccountState,
        initialState: State,
    ): IncomingServerValidationViewModel {
        return IncomingServerValidationViewModel(
            validateServerSettings = {
                delay(50)
                serverSettingsValidationResult
            },
            accountStateRepository = InMemoryAccountStateRepository(
                state = accountState,
            ),
            accountStateLoader = AccountCommonExternalContract.AccountStateLoader { accountState },
            authorizationStateRepository = { true },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = FakeAccountOAuthViewModel(),
            initialState = initialState,
        )
    }

    override fun createTestSubject(
        accountStateRepository: AccountDomainContract.AccountStateRepository,
        accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
        validateServerSettings: ServerValidationDomainContract.UseCase.ValidateServerSettings,
        authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
        certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
        oAuthViewModel: AccountOAuthContract.ViewModel,
        initialState: State,
    ) = IncomingServerValidationViewModel(
        accountStateRepository = accountStateRepository,
        accountStateLoader = accountStateLoader,
        validateServerSettings = validateServerSettings,
        authorizationStateRepository = authorizationStateRepository,
        certificateErrorRepository = certificateErrorRepository,
        oAuthViewModel = oAuthViewModel,
        initialState = initialState,
    )

    override val isIncomingValidation: Boolean = true
}
