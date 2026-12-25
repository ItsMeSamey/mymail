package app.smallthings.email.compat.feature.account.edit.domain.usecase

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterResult
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GetAccountStateTest {

    @Test
    fun `should get account state from repository`() = runTest {
        val testSubject = GetAccountState(
            accountStateRepository = InMemoryAccountStateRepository(state = ACCOUNT_STATE),
        )

        val result = testSubject.execute(ACCOUNT_ID)

        assertThat(result).isEqualTo(ACCOUNT_STATE)
    }

    @Test
    fun `should throw exception WHEN account state repository contains state for different account uuid`() = runTest {
        val testSubject = GetAccountState(
            accountStateRepository = InMemoryAccountStateRepository(
                state = ACCOUNT_STATE.copy(id = AccountIdFactory.create()),
            ),
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID)
        }.isInstanceOf<IllegalStateException>()
            .hasMessage("Account state for $ACCOUNT_ID not found")
    }

    private companion object {
        val ACCOUNT_ID = AccountIdFactory.create()
        const val EMAIL_ADDRESS = "test@example.com"
        val INCOMING_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )
        val OUTGOING_SERVER_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val AUTHORIZATION_STATE = AuthorizationState("authorization state")

        val OPTIONS = AccountOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
            checkFrequencyInMinutes = 15,
            showNotification = true,
        )

        val DISPLAY_OPTIONS = AccountDisplayOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
        )

        val SYNC_OPTIONS = AccountSyncOptions(
            checkFrequencyInMinutes = 15,
            showNotification = true,
        )

        val ACCOUNT_STATE = AccountState(
            id = ACCOUNT_ID,
            emailAddress = EMAIL_ADDRESS,
            incomingServerSettings = INCOMING_SERVER_SETTINGS,
            outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
            authorizationState = AUTHORIZATION_STATE,
            displayOptions = DISPLAY_OPTIONS,
            syncOptions = SYNC_OPTIONS,
        )
    }
}

class LoadAccountStateTest {

    @Test
    fun `should load account state and update account state repository`() = runTest {
        val accountStateRepository = InMemoryAccountStateRepository()
        val testSubject = LoadAccountState(
            accountStateLoader = { _ ->
                ACCOUNT_STATE
            },
            accountStateRepository = accountStateRepository,
        )

        val result = testSubject.execute(ACCOUNT_ID)

        assertThat(result).isEqualTo(ACCOUNT_STATE)
        assertThat(accountStateRepository.getState()).isEqualTo(ACCOUNT_STATE)
    }

    @Test
    fun `should throw exception WHEN account loader returns null`() = runTest {
        val testSubject = LoadAccountState(
            accountStateLoader = { null },
            accountStateRepository = InMemoryAccountStateRepository(),
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID)
        }.isInstanceOf<IllegalStateException>()
            .hasMessage("Account state for $ACCOUNT_ID not found")
    }

    private companion object {
        val ACCOUNT_ID = AccountIdFactory.create()
        const val EMAIL_ADDRESS = "test@example.com"
        val INCOMING_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )
        val OUTGOING_SERVER_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val AUTHORIZATION_STATE = AuthorizationState("authorization state")

        val DISPLAY_OPTIONS = AccountDisplayOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
        )

        val SYNC_OPTIONS = AccountSyncOptions(
            checkFrequencyInMinutes = 15,
            showNotification = true,
        )

        val ACCOUNT_STATE = AccountState(
            id = ACCOUNT_ID,
            emailAddress = EMAIL_ADDRESS,
            incomingServerSettings = INCOMING_SERVER_SETTINGS,
            outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
            authorizationState = AUTHORIZATION_STATE,
            displayOptions = DISPLAY_OPTIONS,
            syncOptions = SYNC_OPTIONS,
        )
    }
}

class SaveServerSettingsTest {

    @Test
    fun `mailbox scope refusal is distinguishable from an ordinary persistence failure`() = runTest {
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE },
            serverSettingsUpdater = { _, _, _, _ ->
                AccountUpdaterResult.Failure(AccountUpdaterFailure.MailboxChangeRequiresNewAccount)
            },
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID, isIncoming = true)
        }.isInstanceOf<MailboxChangeRequiresNewAccountException>()
    }

    @Test
    fun `should get account state and update incoming server settings`() = runTest {
        var recordedAccountId: AccountId? = null
        var recordedIsIncoming: Boolean? = null
        var recordedServerSettings: ServerSettings? = null
        var recordedAuthorizationState: AuthorizationState? = null
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE },
            serverSettingsUpdater = { accountId, isIncoming, serverSettings, authorizationState ->
                recordedAccountId = accountId
                recordedIsIncoming = isIncoming
                recordedServerSettings = serverSettings
                recordedAuthorizationState = authorizationState

                AccountUpdaterResult.Success(accountId)
            },
        )

        testSubject.execute(ACCOUNT_ID, isIncoming = true)

        assertThat(recordedAccountId).isEqualTo(ACCOUNT_ID)
        assertThat(recordedIsIncoming).isEqualTo(true)
        assertThat(recordedServerSettings).isEqualTo(INCOMING_SERVER_SETTINGS)
        assertThat(recordedAuthorizationState).isEqualTo(AUTHORIZATION_STATE)
    }

    @Test
    fun `should throw exception WHEN no incoming server settings present`() = runTest {
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE.copy(incomingServerSettings = null) },
            serverSettingsUpdater = { accountUuid, _, _, _ ->
                AccountUpdaterResult.Success(accountUuid)
            },
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID, isIncoming = true)
        }.isInstanceOf<IllegalStateException>()
            .hasMessage("Server settings not found")
    }

    @Test
    fun `should get account state and update outgoing server settings`() = runTest {
        var recordedAccountId: AccountId? = null
        var recordedIsIncoming: Boolean? = null
        var recordedServerSettings: ServerSettings? = null
        var recordedAuthorizationState: AuthorizationState? = null
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE },
            serverSettingsUpdater = { accountId, isIncoming, serverSettings, authorizationState ->
                recordedAccountId = accountId
                recordedIsIncoming = isIncoming
                recordedServerSettings = serverSettings
                recordedAuthorizationState = authorizationState

                AccountUpdaterResult.Success(accountId)
            },
        )

        testSubject.execute(ACCOUNT_ID, isIncoming = false)

        assertThat(recordedAccountId).isEqualTo(ACCOUNT_ID)
        assertThat(recordedIsIncoming).isEqualTo(false)
        assertThat(recordedServerSettings).isEqualTo(OUTGOING_SERVER_SETTINGS)
        assertThat(recordedAuthorizationState).isEqualTo(AUTHORIZATION_STATE)
    }

    @Test
    fun `should throw exception WHEN no outgoing server settings present`() = runTest {
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE.copy(outgoingServerSettings = null) },
            serverSettingsUpdater = { accountUuid, _, _, _ ->
                AccountUpdaterResult.Success(accountUuid)
            },
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID, isIncoming = false)
        }.isInstanceOf<IllegalStateException>()
            .hasMessage("Server settings not found")
    }

    @Test
    fun `should throw exception WHEN update failed`() = runTest {
        val testSubject = SaveServerSettings(
            getAccountState = { _ -> ACCOUNT_STATE },
            serverSettingsUpdater = { _, _, _, _ ->
                AccountUpdaterResult.Failure(
                    AccountUpdaterFailure.AccountNotFound(ACCOUNT_ID),
                )
            },
        )

        assertFailure {
            testSubject.execute(ACCOUNT_ID, isIncoming = true)
        }.isInstanceOf<IllegalStateException>()
            .hasMessage("Server settings update failed")
    }

    private companion object {
        val ACCOUNT_ID = AccountIdFactory.create()
        const val EMAIL_ADDRESS = "test@example.com"
        val INCOMING_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )
        val OUTGOING_SERVER_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val AUTHORIZATION_STATE = AuthorizationState("authorization state")

        val DISPLAY_OPTIONS = AccountDisplayOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
        )

        val SYNC_OPTIONS = AccountSyncOptions(
            checkFrequencyInMinutes = 15,
            showNotification = true,
        )

        val ACCOUNT_STATE = AccountState(
            id = ACCOUNT_ID,
            emailAddress = EMAIL_ADDRESS,
            incomingServerSettings = INCOMING_SERVER_SETTINGS,
            outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
            authorizationState = AUTHORIZATION_STATE,
            displayOptions = DISPLAY_OPTIONS,
            syncOptions = SYNC_OPTIONS,
        )
    }
}
