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
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import kotlinx.coroutines.delay
import org.junit.Test

class OutgoingServerValidationViewModelTest : BaseServerValidationViewModelTest<OutgoingServerValidationViewModel>() {

    @Test
    fun `should set isIncoming to false`() {
        val testSubject = createTestSubject(
            serverSettingsValidationResult = ServerSettingsValidationResult.Success,
            accountState = AccountState(
                outgoingServerSettings = SERVER_SETTINGS,
            ),
            initialState = State(
                serverSettings = null,
                isLoading = true,
                error = Error.ServerError("server error"),
                isSuccess = true,
            ),
        )

        assertThat(testSubject.isIncomingValidation).isFalse()
    }

    @Test
    fun `POP3 SMTP OAuth is rejected before authorization or network validation`() {
        val outgoing = SERVER_SETTINGS.copy(type = "smtp", authenticationType = AuthType.XOAUTH2)
        val accountState = AccountState(
            incomingServerSettings = SERVER_SETTINGS.copy(type = "pop3"),
            outgoingServerSettings = outgoing,
        )
        val oauth = FakeAccountOAuthViewModel()
        val testSubject = createTestSubject(
            accountStateRepository = InMemoryAccountStateRepository(accountState),
            accountStateLoader = { error("No account load expected") },
            validateServerSettings = { error("No transport expected") },
            authorizationStateRepository = { error("No authorization check expected") },
            certificateErrorRepository = InMemoryServerCertificateErrorRepository(),
            oAuthViewModel = oauth,
            initialState = State(serverSettings = outgoing),
        )

        testSubject.event(ServerValidationContract.Event.LoadAccountStateAndValidate)
        assertThat(testSubject.state.value.error).isEqualTo(Error.Pop3OutgoingOAuthUnsupported)
        assertThat(testSubject.state.value.needsAuthorization).isFalse()
        testSubject.event(ServerValidationContract.Event.OnRetryClicked)
        assertThat(testSubject.state.value.error).isEqualTo(Error.Pop3OutgoingOAuthUnsupported)
    }

    override fun createTestSubject(
        serverSettingsValidationResult: ServerSettingsValidationResult,
        accountState: AccountState,
        initialState: State,
    ): OutgoingServerValidationViewModel {
        return OutgoingServerValidationViewModel(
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
    ) = OutgoingServerValidationViewModel(
        accountStateRepository = accountStateRepository,
        accountStateLoader = accountStateLoader,
        validateServerSettings = validateServerSettings,
        authorizationStateRepository = authorizationStateRepository,
        certificateErrorRepository = certificateErrorRepository,
        oAuthViewModel = oAuthViewModel,
        initialState = initialState,
    )

    override val isIncomingValidation: Boolean = false
}
