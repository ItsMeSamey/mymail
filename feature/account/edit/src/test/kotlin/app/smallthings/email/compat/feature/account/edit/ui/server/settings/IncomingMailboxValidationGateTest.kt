package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountServerSettingsUpdater
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterResult
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class IncomingMailboxValidationGateTest {
    private val accountId = AccountIdFactory.create()
    private val settings = ServerSettings(
        type = "imap", host = "mail.example.invalid", port = 993,
        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        authenticationType = AuthType.PLAIN, username = "synthetic-user",
        password = "synthetic-password", clientCertificateAlias = null,
    )

    @Test
    fun `a refused incoming edit renders guidance before constructing validation`() = runTest {
        val result = createIncomingMailboxValidationPage(
            accountId = accountId,
            getStagedState = { AccountState(id = accountId, incomingServerSettings = settings) },
            updater = checker { id, candidate ->
                assertThat(id).isEqualTo(accountId)
                assertThat(candidate).isEqualTo(settings)
                AccountUpdaterFailure.MailboxChangeRequiresNewAccount
            },
            renderFailure = { it },
            renderValidation = { error("Refused scope must not open the validation screen") },
        )

        assertThat(result).isEqualTo(AccountUpdaterFailure.MailboxChangeRequiresNewAccount)
    }

    @Test
    fun `a candidate replaced during preflight cannot open validation`() = runTest {
        var stagedState = AccountState(id = accountId, incomingServerSettings = settings)
        val result = createIncomingMailboxValidationPage(
            accountId = accountId,
            getStagedState = { stagedState },
            updater = checker { _, _ ->
                stagedState = stagedState.copy(incomingServerSettings = settings.copy(host = "other.example.invalid"))
                null
            },
            renderFailure = { it },
            renderValidation = { error("Replaced candidate must be checked before validation") },
        )

        assertThat(result).isInstanceOf<AccountUpdaterFailure.UnknownError>()
    }

    @Test
    fun `an unchanged allowed incoming candidate opens the validation screen`() = runTest {
        val result = createIncomingMailboxValidationPage(
            accountId = accountId,
            getStagedState = { AccountState(id = accountId, incomingServerSettings = settings) },
            updater = checker { _, _ -> null },
            renderFailure = { error("Allowed mailbox must reach validation") },
            renderValidation = { checked ->
                assertThat(checked.id).isEqualTo(accountId)
                assertThat(checked.incomingServerSettings).isEqualTo(settings)
                "validation screen"
            },
        )

        assertThat(result).isEqualTo("validation screen")
    }

    private fun checker(
        check: suspend (AccountId, ServerSettings) -> AccountUpdaterFailure?,
    ) = object : AccountServerSettingsUpdater {
        override suspend fun checkIncomingMailboxScope(accountId: AccountId, serverSettings: ServerSettings) =
            check(accountId, serverSettings)

        override suspend fun updateServerSettings(
            accountId: AccountId,
            isIncoming: Boolean,
            serverSettings: ServerSettings,
            authorizationState: AuthorizationState?,
        ): AccountUpdaterResult = error("Preflight must not update account settings")
    }
}
