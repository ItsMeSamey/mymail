package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.core.android.testing.mvi.assertThatAndMviTurbinesConsumed
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.MailConnectionSecurity
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountIdFactory

class ModifyOutgoingServerSettingsViewModelTest {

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
    fun `failed server load can retry without submitting an empty form`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val accountState = AccountState(
            id = accountId,
            emailAddress = "test@example.com",
            outgoingServerSettings = ServerSettings(
                "smtp",
                "smtp.example.com",
                123,
                MailConnectionSecurity.SSL_TLS_REQUIRED,
                AuthType.PLAIN,
                "username",
                "password",
                clientCertificateAlias = null,
                extra = emptyMap(),
            ),
        )
        var attempts = 0
        val testSubject = ModifyOutgoingServerSettingsViewModel(
            accountId = accountId,
            accountStateLoader = { _ ->
                delay(50)
                if (++attempts == 1) error("Unavailable")
                accountState
            },
            validator = FakeOutgoingServerSettingsValidator(),
            accountStateRepository = InMemoryAccountStateRepository(),
            initialState = State(),
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, State(loadState = ServerSettingsLoadState.Loading))

        testSubject.event(Event.LoadAccountState)
        assertThat(turbines.awaitStateItem().loadState).isEqualTo(ServerSettingsLoadState.Failed)
        testSubject.event(Event.OnNextClicked)
        testSubject.event(Event.RetryLoadAccountState)
        assertThat(turbines.awaitStateItem().loadState).isEqualTo(ServerSettingsLoadState.Loading)

        assertThatAndMviTurbinesConsumed(
            actual = turbines.awaitStateItem(),
            turbines = turbines,
        ) {
            isEqualTo(
                State(
                    server = StringInputField(value = "smtp.example.com"),
                    security = ConnectionSecurity.TLS,
                    port = NumberInputField(value = 123L),
                    authenticationType = AuthenticationType.PasswordCleartext,
                    username = StringInputField(value = "username"),
                    password = StringInputField(value = "password"),
                ),
            )
        }
    }
}
