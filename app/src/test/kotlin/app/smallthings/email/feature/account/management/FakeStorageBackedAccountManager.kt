package app.smallthings.email.legacy.account

import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.preferences.ImportedAccountPublisher
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.koin.dsl.binds
import org.koin.dsl.module

internal val storageBackedImportAccountModule = module {
    single {
        FakeStorageBackedAccountManager(
            storageProvider = get(),
            accountStorageHandler = get(),
            accountDefaultsProvider = get(),
        )
    } binds arrayOf(LegacyAccountManager::class, ImportedAccountPublisher::class)
}

/** Loads accounts written to the test's preference storage instead of returning unstubbed mock results. */
class FakeStorageBackedAccountManager(
    private val storageProvider: StorageProvider,
    private val accountStorageHandler: AccountStorageHandler,
    private val accountDefaultsProvider: AccountDefaultsProvider,
) : LegacyAccountManager, ImportedAccountPublisher {
    override fun findAll(): List<LegacyAccount> {
        val storage = storageProvider.storage
        return storage.getStringOrNull("accountUuids")
            ?.split(',')
            ?.filter { it.isNotEmpty() }
            ?.map { accountId -> load(AccountIdFactory.of(accountId)) }
            ?: emptyList()
    }

    override fun findById(accountId: AccountId): LegacyAccount? =
        findAll().firstOrNull { it.id == accountId }

    override fun observeAll(): Flow<List<LegacyAccount>> = flowOf(findAll())

    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = flowOf(findById(accountId))

    override fun moveAccount(accountId: AccountId, newPosition: Int) = error("Not supported by this fake")

    override suspend fun create(account: LegacyAccount) = createSync(account)

    override fun createSync(account: LegacyAccount) {
        store(account, emptyMap())
    }

    override suspend fun publishImportedAccount(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
        store(account, pendingFolderSettings)
    }

    private fun store(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.save(account, storageProvider.storage, editor)
        pendingFolderSettings.forEach { (key, value) -> editor.putString(key, value) }
        check(editor.commit())
    }

    override suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        updateSync(accountId, transform)

    override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        findById(accountId)?.let(transform)?.also { createSync(it) }

    private fun load(accountId: AccountId): LegacyAccount {
        val storage = storageProvider.storage
        val account = accountStorageHandler.load(accountId, storage)
        return accountDefaultsProvider.applyOverwrites(account, storage)
    }
}

class AccountStateLoaderTest {

    @Test
    fun `loadAccountState() SHOULD return null when accountManager returns null`() = runTest {
        val accountManager = FakeLegacyAccountManager()
        val testSubject = AccountStateLoader(accountManager)

        val result = testSubject.loadAccountState(ACCOUNT_ID)

        assertThat(result).isNull()
    }

    @Test
    fun `loadAccountState() SHOULD return account when present in accountManager`() = runTest {
        val account = LegacyAccount(
            id = ACCOUNT_ID,
            name = "name",
            email = "emailAddress",
            profile = ProfileDto(
                id = ACCOUNT_ID,
                name = "name",
                color = -1,
                avatar = AvatarDto(
                    accountId = ACCOUNT_ID,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "NA",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            incomingServerSettings = INCOMING_SERVER_SETTINGS,
            outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
            identities = listOf(Identity()),
            oAuthState = "oAuthState",
            isHideUserAgent = true,
        )
        val accountManager = FakeLegacyAccountManager(listOf(account))
        val testSubject = AccountStateLoader(accountManager)

        val result = testSubject.loadAccountState(ACCOUNT_ID)

        assertThat(result).isEqualTo(
            AccountState(
                id = ACCOUNT_ID,
                emailAddress = "emailAddress",
                incomingServerSettings = INCOMING_SERVER_SETTINGS,
                outgoingServerSettings = OUTGOING_SERVER_SETTINGS,
                authorizationState = AuthorizationState("oAuthState"),
                isHideUserAgent = true,
            ),
        )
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
    }
}
