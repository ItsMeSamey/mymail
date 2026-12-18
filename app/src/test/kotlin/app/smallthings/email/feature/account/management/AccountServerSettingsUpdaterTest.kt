package app.smallthings.email.legacy.account

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterResult
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlinx.coroutines.test.runTest
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.core.android.account.ExistingMailboxScopeChangeException
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.backends.AccountAuthStateStorage
import java.io.IOException
import org.junit.Before
import org.junit.Test

class AccountServerSettingsUpdaterTest {

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `incoming edit preflight checks the stored scope without calling update`() = runTest {
        val account = createAccount(ACCOUNT_ID)
        val manager = object : FakeLegacyAccountManager(listOf(account)) {
            override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
                error("Incoming mailbox preflight must not write settings")
            }
        }
        val updater = AccountServerSettingsUpdater(manager)

        assertThat(updater.checkIncomingMailboxScope(
            ACCOUNT_ID, account.incomingServerSettings.copy(password = "synthetic-replacement"),
        )).isNull()
        assertThat(updater.checkIncomingMailboxScope(
            ACCOUNT_ID, account.incomingServerSettings.copy(host = "other.example.invalid"),
        )).isEqualTo(AccountUpdaterFailure.MailboxChangeRequiresNewAccount)
        assertThat(manager.findById(ACCOUNT_ID)).isEqualTo(account)
    }

    @Test
    fun `incoming mailbox refusal stays a distinct result with existing authorization intact`() = runTest {
        val account = createAccount(ACCOUNT_ID).copy(oAuthState = "synthetic-original")
        val manager = object : FakeLegacyAccountManager(listOf(account)) {
            override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
                throw ExistingMailboxScopeChangeException()
            }
        }

        val result = AccountServerSettingsUpdater(manager).updateServerSettings(
            ACCOUNT_ID, true, INCOMING_SERVER_SETTINGS.copy(host = "another.example.invalid"),
            AuthorizationState("synthetic-replacement"),
        )

        assertThat(result).isEqualTo(
            AccountUpdaterResult.Failure(AccountUpdaterFailure.MailboxChangeRequiresNewAccount),
        )
        assertThat(manager.findById(ACCOUNT_ID)).isEqualTo(account)
    }

    @Test
    fun `updateServerSettings() SHOULD return account not found exception WHEN none present with uuid`() = runTest {
        val accountManager = FakeLegacyAccountManager()
        val testSubject = AccountServerSettingsUpdater(accountManager)

        val result = testSubject.updateServerSettings(
            accountId = ACCOUNT_ID,
            isIncoming = true,
            serverSettings = INCOMING_SERVER_SETTINGS,
            authorizationState = AUTHORIZATION_STATE,
        )

        assertThat(result).isEqualTo(
            AccountUpdaterResult.Failure(
                error = AccountUpdaterFailure.AccountNotFound(ACCOUNT_ID),
            ),
        )
    }

    @Test
    fun `updateServerSettings() SHOULD return success with updated incoming settings WHEN is incoming`() = runTest {
        val accountManager = FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID)))
        val updatedIncomingServerSettings = INCOMING_SERVER_SETTINGS.copy(password = "synthetic-replacement")
        val updatedAuthorizationState = AuthorizationState("new")
        val testSubject = AccountServerSettingsUpdater(accountManager)

        val result = testSubject.updateServerSettings(
            accountId = ACCOUNT_ID,
            isIncoming = true,
            serverSettings = updatedIncomingServerSettings,
            authorizationState = updatedAuthorizationState,
        )

        assertThat(result).isEqualTo(AccountUpdaterResult.Success(ACCOUNT_ID))

        val legacyAccount = accountManager.findById(ACCOUNT_ID)
        assertThat(legacyAccount).isNotNull().all {
            prop(LegacyAccount::incomingServerSettings).isEqualTo(updatedIncomingServerSettings)
            prop(LegacyAccount::outgoingServerSettings).isEqualTo(OUTGOING_SERVER_SETTINGS)
            prop(LegacyAccount::oAuthState).isEqualTo(updatedAuthorizationState.value)
        }
    }

    @Test
    fun `updateServerSettings() SHOULD return success with updated outgoing settings WHEN is not incoming`() = runTest {
        val accountManager = FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID)))
        val updatedOutgoingServerSettings = OUTGOING_SERVER_SETTINGS.copy(port = 123)
        val updatedAuthorizationState = AuthorizationState("new")
        val testSubject = AccountServerSettingsUpdater(accountManager)

        val result = testSubject.updateServerSettings(
            accountId = ACCOUNT_ID,
            isIncoming = false,
            serverSettings = updatedOutgoingServerSettings,
            authorizationState = updatedAuthorizationState,
        )

        assertThat(result).isEqualTo(AccountUpdaterResult.Success(ACCOUNT_ID))

        val k9Account = accountManager.findById(ACCOUNT_ID)
        assertThat(k9Account).isNotNull().all {
            prop(LegacyAccount::incomingServerSettings).isEqualTo(INCOMING_SERVER_SETTINGS)
            prop(LegacyAccount::outgoingServerSettings).isEqualTo(updatedOutgoingServerSettings)
            prop(LegacyAccount::oAuthState).isEqualTo(updatedAuthorizationState.value)
        }
    }

    @Test
    fun `updateServerSettings() SHOULD return unknown error when exception thrown`() = runTest {
        val accountManager = FailingSaveAccountManager(listOf(createAccount(ACCOUNT_ID)))
        val testSubject = AccountServerSettingsUpdater(accountManager)

        val result = testSubject.updateServerSettings(
            accountId = ACCOUNT_ID,
            isIncoming = true,
            serverSettings = INCOMING_SERVER_SETTINGS,
            authorizationState = AUTHORIZATION_STATE,
        )

        assertThat(result).isInstanceOf<AccountUpdaterResult.Failure>()
            .prop(AccountUpdaterResult.Failure::error).isInstanceOf<AccountUpdaterFailure.UnknownError>()
            .prop(AccountUpdaterFailure.UnknownError::error).isInstanceOf<Exception>()
    }

    @Test
    fun `a refresh started before saving another client cannot overwrite or clear its tokens`() = runTest {
        val manager = FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID).copy(oAuthState = "old-client")))
        val storage = AccountAuthStateStorage(manager, checkNotNull(manager.findById(ACCOUNT_ID)))
        val captured = storage.getAuthorizationState()
        AccountServerSettingsUpdater(manager).updateServerSettings(
            ACCOUNT_ID, true, INCOMING_SERVER_SETTINGS, AuthorizationState("new-client"),
        )

        assertThat(storage.updateAuthorizationStateIfUnchanged(captured, "old-client-refreshed")).isEqualTo(false)
        assertThat(storage.updateAuthorizationStateIfUnchanged(captured, null)).isEqualTo(false)
        assertThat(manager.findById(ACCOUNT_ID)?.oAuthState).isEqualTo("new-client")
    }

    @Test
    fun `refresh of the current client updates its tokens`() {
        val manager = FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID).copy(oAuthState = "current-client")))
        val storage = AccountAuthStateStorage(manager, checkNotNull(manager.findById(ACCOUNT_ID)))

        assertThat(storage.updateAuthorizationStateIfUnchanged("current-client", "refreshed")).isEqualTo(true)
        assertThat(manager.findById(ACCOUNT_ID)?.oAuthState).isEqualTo("refreshed")
    }

    @Test
    fun `saving IMAP settings retains custom client registration and identity`() = runTest {
        val manager = FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID)))
        val extras = app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.createExtra(
            autoDetectNamespace = true,
            pathPrefix = null,
            useCompression = false,
            sendClientInfo = false,
            clientIdPresetKey = "custom",
            clientIdCustomName = "My client",
            clientIdCustomVersion = "1.0",
            clientIdOauthClientId = "my-registration",
            clientIdOauthRedirectUri = "http://127.0.0.1/registered",
        )
        AccountServerSettingsUpdater(manager).updateServerSettings(
            ACCOUNT_ID, true, INCOMING_SERVER_SETTINGS.copy(type = "imap", extra = extras), AUTHORIZATION_STATE,
        )

        assertThat(manager.findById(ACCOUNT_ID)?.incomingServerSettings?.extra).isEqualTo(extras)
        assertThat(manager.findById(ACCOUNT_ID)?.useCompression).isEqualTo(false)
        assertThat(manager.findById(ACCOUNT_ID)?.isSendClientInfoEnabled).isEqualTo(false)
    }

    @Test
    fun `cached authorization compare performs no account write and still rejects stale or missing accounts`() {
        val manager = object : FakeLegacyAccountManager(listOf(createAccount(ACCOUNT_ID).copy(oAuthState = "current"))) {
            var writes = 0
            override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
                writes++
                return super.updateSync(accountId, transform)
            }
        }
        val storage = AccountAuthStateStorage(manager, checkNotNull(manager.findById(ACCOUNT_ID)))
        assertThat(storage.updateAuthorizationStateIfUnchanged("current", "current")).isEqualTo(true)
        assertThat(storage.updateAuthorizationStateIfUnchanged("stale", "stale")).isEqualTo(false)
        assertThat(manager.writes).isEqualTo(0)
        val missing = AccountAuthStateStorage(FakeLegacyAccountManager(), createAccount(ACCOUNT_ID))
        assertThat(missing.updateAuthorizationStateIfUnchanged(null, null)).isEqualTo(false)
    }

    @Test
    fun `a backend with changed incoming or outgoing settings cannot read the successor authorization`() {
        for (isIncoming in listOf(true, false)) {
            val old = createAccount(ACCOUNT_ID).copy(oAuthState = "original")
            val manager = FakeLegacyAccountManager(listOf(old))
            val storage = AccountAuthStateStorage(manager, old)
            val changedSettings = if (isIncoming) {
                old.copy(incomingServerSettings = old.incomingServerSettings.copy(host = "new.example.org"))
            } else {
                old.copy(outgoingServerSettings = old.outgoingServerSettings.copy(username = "different"))
            }
            val revised = changedSettings.copy(oAuthState = "successor")
            manager.updateSync(ACCOUNT_ID) { revised }

            assertFailure { storage.getAuthorizationState() }.isInstanceOf<IOException>()
            assertFailure { storage.updateAuthorizationState(null) }.isInstanceOf<IOException>()
            assertThat(storage.updateAuthorizationStateIfUnchanged("successor", "successor")).isEqualTo(false)
            assertThat(storage.updateAuthorizationStateIfUnchanged("successor", null)).isEqualTo(false)
            assertThat(AccountAuthStateStorage(manager, revised).getAuthorizationState()).isEqualTo("successor")
        }
    }

    @Test
    fun `a backend compares its captured OAuth settings even if the original map is mutated`() {
        val settingsExtras = mutableMapOf<String, String?>("client" to "original")
        val account = createAccount(ACCOUNT_ID).copy(
            incomingServerSettings = INCOMING_SERVER_SETTINGS.copy(extra = settingsExtras),
        )
        val manager = FakeLegacyAccountManager(listOf(account))
        val storage = AccountAuthStateStorage(manager, account)
        settingsExtras["client"] = "replacement"

        assertFailure { storage.getAuthorizationState() }.isInstanceOf<IOException>()
        assertThat(storage.updateAuthorizationStateIfUnchanged(AUTHORIZATION_STATE.value, null)).isEqualTo(false)
        assertThat(manager.findById(ACCOUNT_ID)?.oAuthState).isEqualTo(AUTHORIZATION_STATE.value)
    }

    @Test
    fun `a removed account binding fails transiently before using authorization state`() {
        val storage = AccountAuthStateStorage(FakeLegacyAccountManager(), createAccount(ACCOUNT_ID))

        assertFailure { storage.getAuthorizationState() }.isInstanceOf<IOException>()
        assertFailure { storage.updateAuthorizationState(null) }.isInstanceOf<IOException>()
    }

    private companion object {
        val INCOMING_SERVER_SETTINGS = ServerSettings(
            type = "pop3",
            host = "pop.example.org",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
            extra = emptyMap(),
        )

        val OUTGOING_SERVER_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.org",
            port = 587,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
            extra = emptyMap(),
        )

        val AUTHORIZATION_STATE = AuthorizationState("auth state")

        fun createAccount(accountId: AccountId): LegacyAccount {
            return LegacyAccount(
                id = accountId,
                name = "Account",
                email = "user@example.com",
                profile = ProfileDto(
                    id = accountId,
                    name = "Account",
                    color = -1,
                    avatar = AvatarDto(
                        accountId = accountId,
                        avatarType = AvatarTypeDto.MONOGRAM,
                        avatarMonogram = "AC",
                        avatarImageUri = null,
                        avatarIconName = null,
                    ),
                ),
                incomingServerSettings = INCOMING_SERVER_SETTINGS,
                outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
                oAuthState = AUTHORIZATION_STATE.value,
                identities = listOf(Identity(email = "user@example.com")),
            )
        }
    }

    private class FailingSaveAccountManager(accounts: List<LegacyAccount>) : FakeLegacyAccountManager(accounts) {
        override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
            error("Simulated save failure")
        }
    }
}
