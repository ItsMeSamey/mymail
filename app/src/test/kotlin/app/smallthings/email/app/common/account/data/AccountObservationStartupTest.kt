package app.smallthings.email.app.common.account.data

import app.cash.turbine.test
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_COLOR
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_NAME
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import app.smallthings.email.feature.account.storage.mapper.DefaultAccountProfileDataMapper
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AccountObservationStartupTest {
    @Test
    fun `cold observation queues storage while warm observers immediately see live membership`() = runTest {
        val id = AccountIdFactory.create()
        val active = LegacyAccount(
            id = id, name = "First", email = "first@example.invalid", profile = mock(),
            incomingServerSettings = mock(), outgoingServerSettings = mock(), identities = emptyList(),
            isFinishedSetup = true,
        )
        val unfinished = active.copy(id = AccountIdFactory.create(), isFinishedSetup = false)
        val replacement = active.copy(name = "Recreated", email = "new@example.invalid")
        val storage = mock<AccountLocalDataSource>()
        whenever(storage.loadAll()).thenReturn(listOf(active, unfinished))
        whenever(storage.getById(id)).thenReturn(replacement)
        val manager = DefaultLegacyAccountManager(
            storage, LegacyInMemoryAccountCache(), mock(), StandardTestDispatcher(testScheduler),
        )

        val cold = mutableListOf<List<LegacyAccount>>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeAll().toList(cold) }
        verify(storage, never()).loadAll()
        assertThat(cold).isEmpty()
        runCurrent()
        assertThat(cold).containsExactly(listOf(active))

        val warm = mutableListOf<List<LegacyAccount>>()
        val selected = mutableListOf<LegacyAccount?>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeAll().toList(warm) }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeById(id).toList(selected) }
        assertThat(warm).containsExactly(listOf(active))
        assertThat(selected).containsExactly(active)

        manager.delete(id)
        runCurrent()
        manager.createSync(replacement)
        runCurrent()
        assertThat(warm).containsExactly(listOf(active), emptyList<LegacyAccount>(), listOf(replacement))
        assertThat(selected).containsExactly(active, null, replacement)
        verify(storage).loadAll()
    }
}

class DefaultAccountProfileLocalDataSourceTest {

    @Test
    fun `getAll should return all account profiles`() = runTest {
        // Arrange
        val accountId1 = AccountIdFactory.create()
        val legacyAccount1 = createLegacyAccount(accountId1)
        val accountProfile1 = createAccountProfile(accountId1)

        val accountId2 = AccountIdFactory.create()
        val legacyAccount2 = createLegacyAccount(accountId2)
        val accountProfile2 = createAccountProfile(accountId2)

        val testSubject = createTestSubject(listOf(legacyAccount1, legacyAccount2))

        // Act / Assert
        testSubject.getAll().test {
            val profiles = awaitItem()
            assertThat(profiles).isEqualTo(listOf(accountProfile1, accountProfile2))
        }
    }

    @Test
    fun `getAll should return empty list when no accounts found`() = runTest {
        // Arrange
        val testSubject = createTestSubject(emptyList())

        // Act / Assert
        testSubject.getAll().test {
            val result = awaitItem()
            assertThat(result).isEqualTo(emptyList())
        }
    }

    @Test
    fun `getById should return account profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val legacyAccount = createLegacyAccount(accountId)
        val accountProfile = createAccountProfile(accountId)
        val testSubject = createTestSubject(listOf(legacyAccount))

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(accountProfile)
        }
    }

    @Test
    fun `getById should return null when account is not found`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val testSubject = createTestSubject(emptyList())

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(null)
        }
    }

    @Test
    fun `update should save account profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val legacyAccount = createLegacyAccount(accountId)
        val accountProfile = createAccountProfile(accountId)

        val updatedName = "updatedName"
        val updatedAccountProfile = accountProfile.copy(name = updatedName)

        val testSubject = createTestSubject(listOf(legacyAccount))

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(accountProfile)

            testSubject.update(updatedAccountProfile)

            assertThat(awaitItem()).isEqualTo(updatedAccountProfile)
        }
    }

    @Test
    fun `update cannot report success for a removed account`() = runTest {
        val testSubject = createTestSubject(emptyList())
        val removed = createAccountProfile(AccountIdFactory.create())

        assertFailure { testSubject.update(removed) }.isInstanceOf<IllegalStateException>()
    }

    private companion object Companion {
        fun createLegacyAccount(
            id: AccountId,
            displayName: String = PROFILE_NAME,
            color: Int = PROFILE_COLOR,
        ): LegacyAccount {
            return LegacyAccount(
                id = id,
                name = displayName,
                email = "demo@example.com",
                profile = ProfileDto(
                    id = id,
                    name = displayName,
                    color = color,
                    avatar = AvatarDto(
                        accountId = id,
                        avatarType = AvatarTypeDto.ICON,
                        avatarMonogram = null,
                        avatarImageUri = null,
                        avatarIconName = "star",
                    ),
                ),
                identities = listOf(
                    Identity(
                        signatureUse = false,
                        description = "Demo User",
                    ),
                ),
                incomingServerSettings = ServerSettings(
                    type = "imap",
                    host = "imap.example.com",
                    port = 993,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "test",
                    password = "password",
                    clientCertificateAlias = null,
                ),
                outgoingServerSettings = ServerSettings(
                    type = "smtp",
                    host = "smtp.example.com",
                    port = 465,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "test",
                    password = "password",
                    clientCertificateAlias = null,
                ),
            )
        }

        private fun createAccountProfile(
            accountId: AccountId,
            name: String = PROFILE_NAME,
            color: Int = PROFILE_COLOR,
        ): AccountProfile {
            return AccountProfile(
                id = accountId,
                name = name,
                color = color,
                avatar = Avatar.Icon(
                    accountId = accountId,
                    name = "star",
                ),
            )
        }

        private fun createTestSubject(
            accounts: List<LegacyAccount>,
        ): DefaultAccountProfileLocalDataSource {
            return DefaultAccountProfileLocalDataSource(
                accountManager = FakeLegacyAccountManager(
                    initialAccounts = accounts,
                ),
                dataMapper = DefaultAccountProfileDataMapper(
                    avatarMapper = DefaultAvatarDataMapper(),
                ),
            )
        }
    }
}

class FakeAccountProfileRepository(
    val profiles: MutableStateFlow<List<AccountProfile>> = MutableStateFlow(emptyList()),
) : AccountProfileRepository {

    override fun getAll(): Flow<List<AccountProfile>> = profiles

    override fun getById(id: AccountId): Flow<AccountProfile?> {
        TODO("Not yet implemented")
    }

    override suspend fun update(accountProfile: AccountProfile) {
        TODO("Not yet implemented")
    }
}

class LegacyAccountLocalDataSourceTest {

    private val fakeStorageProvider = FakeStorageProvider()
    private val fakeAccountStorageHandler = FakeAccountStorageHandler()
    private val fakeAccountDefaultsProvider = FakeAccountDefaultsProvider()

    @Test
    fun `loadAll should return accounts in exact display order specified by accountUuids`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()
        val accountId3 = AccountIdFactory.create()

        val account1 = createFakeAccount(accountId1, "Account 1")
        val account2 = createFakeAccount(accountId2, "Account 2")
        val account3 = createFakeAccount(accountId3, "Account 3")

        fakeAccountStorageHandler.setAccount(account1)
        fakeAccountStorageHandler.setAccount(account2)
        fakeAccountStorageHandler.setAccount(account3)

        // Storage with accounts reordered as 2, 1, 3
        val fakeStorage = FakeStorage(mapOf("accountUuids" to "$accountId2,$accountId1,$accountId3"))
        val testSubject = createTestSubject(fakeStorage)

        val result = testSubject.loadAll()

        assertThat(result).containsExactly(account2, account1, account3)
    }

    @Test
    fun `loadAll should return empty list when accountUuids is missing`() {
        val testSubject = createTestSubject(FakeStorage(emptyMap()))

        val result = testSubject.loadAll()

        assertThat(result).isEmpty()
    }

    @Test
    fun `getById should return account when ID exists in accountUuids`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()
        val account1 = createFakeAccount(accountId1, "Account 1")

        fakeAccountStorageHandler.setAccount(account1)
        val fakeStorage = FakeStorage(mapOf("accountUuids" to "$accountId1,$accountId2"))
        val testSubject = createTestSubject(fakeStorage)

        val result = testSubject.getById(accountId1)

        assertThat(result).isEqualTo(account1)
    }

    @Test
    fun `getById should return null when ID is not present in accountUuids`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()

        val fakeStorage = FakeStorage(mapOf("accountUuids" to accountId1.toString()))
        val testSubject = createTestSubject(fakeStorage)

        val result = testSubject.getById(accountId2)

        assertThat(result).isNull()
    }

    @Test
    fun `save should delegate to accountStorageHandler and commit storageEditor`() {
        val account = createFakeAccount(AccountIdFactory.create(), "Account")
        val testSubject = createTestSubject(FakeStorage(emptyMap()))

        testSubject.save(account)

        assertThat(fakeAccountStorageHandler.savedAccounts).contains(account)
        assertThat(fakeStorageProvider.committedValues).isEqualTo(mapOf("accountId" to account.id.toString()))
    }

    @Test
    fun `imported pending folder and account settings share one commit`() {
        val account = createFakeAccount(AccountIdFactory.create(), "Imported")
        val pending = mapOf("${account.id}.INBOX.syncEnabled" to "true")
        val testSubject = createTestSubject(FakeStorage())

        testSubject.save(account, pending)

        assertThat(fakeStorageProvider.editorCount).isEqualTo(1)
        assertThat(fakeStorageProvider.committedValues).isEqualTo(pending + ("accountId" to account.id.toString()))
    }

    @Test
    fun `failed imported settings commit exposes neither account nor pending folder keys`() {
        val account = createFakeAccount(AccountIdFactory.create(), "Imported")
        val pending = mapOf("${account.id}.INBOX.syncEnabled" to "true")
        fakeStorageProvider.commitSucceeds = false
        val testSubject = createTestSubject(FakeStorage())

        assertFailure { testSubject.save(account, pending) }.isInstanceOf<IllegalStateException>()

        assertThat(fakeStorageProvider.editorCount).isEqualTo(1)
        assertThat(fakeStorageProvider.committedValues).isEmpty()
        assertThat(testSubject.getById(account.id)).isNull()
    }

    @Test
    fun `save should fail when storage commit fails`() {
        val account = createFakeAccount(AccountIdFactory.create(), "Account")
        fakeStorageProvider.commitSucceeds = false
        val testSubject = createTestSubject(FakeStorage(emptyMap()))

        assertFailure { testSubject.save(account) }
            .isInstanceOf<IllegalStateException>()
            .hasMessage("Failed to save account settings")
    }

    @Test
    fun `delete should delegate to accountStorageHandler and commit storageEditor`() {
        val accountId = AccountIdFactory.create()
        val testSubject = createTestSubject(FakeStorage(emptyMap()))

        testSubject.delete(accountId)

        assertThat(fakeAccountStorageHandler.deletedAccountIds).contains(accountId)
        assertThat(fakeStorageProvider.committedRemovals).contains(accountId.toString())
    }

    private fun createTestSubject(storage: Storage): LegacyAccountLocalDataSource {
        fakeStorageProvider.storageInstance = storage
        return LegacyAccountLocalDataSource(
            storageProvider = fakeStorageProvider,
            accountStorageHandler = fakeAccountStorageHandler,
            accountDefaultsProvider = fakeAccountDefaultsProvider,
        )
    }

    private companion object Companion {
        fun createFakeAccount(
            id: AccountId,
            name: String,
        ): LegacyAccount {
            return LegacyAccount(
                id = id,
                name = name,
                email = "user@example.com",
                profile = ProfileDto(
                    id = id,
                    name = name,
                    color = -1,
                    avatar = AvatarDto(
                        accountId = id,
                        avatarType = AvatarTypeDto.MONOGRAM,
                        avatarMonogram = "NA",
                        avatarImageUri = null,
                        avatarIconName = null,
                    ),
                ),
                incomingServerSettings = ServerSettings(
                    type = "imap",
                    host = "host",
                    port = 993,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "user",
                    password = "pass",
                    clientCertificateAlias = null,
                ),
                outgoingServerSettings = ServerSettings(
                    type = "smtp",
                    host = "host",
                    port = 465,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "user",
                    password = "pass",
                    clientCertificateAlias = null,
                ),
                identities = emptyList(),
            )
        }
    }

    private class FakeStorage(private val values: Map<String, String> = emptyMap()) : Storage {
        override fun isEmpty(): Boolean = values.isEmpty()
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun getAll(): Map<String, String> = values
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key]?.toBoolean() ?: defValue
        override fun getInt(key: String, defValue: Int): Int = values[key]?.toIntOrNull() ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key]?.toLongOrNull() ?: defValue
        override fun getString(key: String): String = values[key] ?: error("No value for $key")
        override fun getStringOrDefault(key: String, defValue: String): String = values[key] ?: defValue
        override fun getStringOrNull(key: String): String? = values[key]
    }

    private class FakeStorageEditor(
        private val storageProvider: FakeStorageProvider,
    ) : StorageEditor {
        val values = mutableMapOf<String, String?>()
        val removedKeys = mutableListOf<String>()

        override fun putBoolean(key: String, value: Boolean): StorageEditor {
            values[key] = value.toString()
            return this
        }

        override fun putInt(key: String, value: Int): StorageEditor {
            values[key] = value.toString()
            return this
        }

        override fun putLong(key: String, value: Long): StorageEditor {
            values[key] = value.toString()
            return this
        }

        override fun putString(key: String, value: String?): StorageEditor {
            values[key] = value
            return this
        }

        override fun remove(key: String): StorageEditor {
            values.remove(key)
            removedKeys.add(key)
            return this
        }

        override fun commit(): Boolean {
            if (!storageProvider.commitSucceeds) return false
            storageProvider.committedValues.putAll(values)
            storageProvider.committedRemovals.addAll(removedKeys)
            return true
        }
    }

    private class FakeStorageProvider : StorageProvider {
        lateinit var storageInstance: Storage
        var commitSucceeds = true
        var editorCount = 0
            private set
        val committedValues = mutableMapOf<String, String?>()
        val committedRemovals = mutableListOf<String>()

        override val storage: Storage get() = storageInstance
        override fun createStorageEditor(): StorageEditor {
            editorCount++
            return FakeStorageEditor(this)
        }
    }

    private class FakeAccountStorageHandler : AccountStorageHandler {
        private val accounts = mutableMapOf<AccountId, LegacyAccount>()
        val savedAccounts = mutableListOf<LegacyAccount>()
        val deletedAccountIds = mutableListOf<AccountId>()

        fun setAccount(account: LegacyAccount) {
            accounts[account.id] = account
        }

        override fun load(accountId: AccountId, storage: Storage): LegacyAccount {
            return accounts[accountId] ?: error("Account not found: $accountId")
        }

        override fun save(data: LegacyAccount, storage: Storage, editor: StorageEditor) {
            editor.putString("accountId", data.id.toString())
            savedAccounts.add(data)
            accounts[data.id] = data
        }

        override fun delete(accountId: AccountId, storage: Storage, editor: StorageEditor) {
            editor.remove(accountId.toString())
            deletedAccountIds.add(accountId)
            accounts.remove(accountId)
        }
    }

    private class FakeAccountDefaultsProvider : AccountDefaultsProvider {
        override fun applyDefaults(account: LegacyAccount): LegacyAccount = account
        override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount = account
    }
}

class LegacyInMemoryAccountCacheTest {

    private val testSubject = LegacyInMemoryAccountCache()

    @Test
    fun `findAll should return empty list initially`() {
        val result = testSubject.findAll()

        assertThat(result).isEmpty()
    }

    @Test
    fun `findById should return null when account is not cached`() {
        val accountId = AccountIdFactory.create()

        val result = testSubject.findById(accountId)

        assertThat(result).isNull()
    }

    @Test
    fun `update should add new account and update observeAll`() = runTest {
        val account = createFakeAccount(name = "Account 1")

        testSubject.observeAll().test {
            assertThat(awaitItem()).isEmpty()

            testSubject.update(account)

            assertThat(awaitItem()).containsExactly(account)
            assertThat(testSubject.findAll()).containsExactly(account)
            assertThat(testSubject.findById(account.id)).isEqualTo(account)
        }
    }

    @Test
    fun `update should modify existing account when account with same ID is updated`() = runTest {
        val initialAccount = createFakeAccount(name = "Original Name")
        testSubject.update(initialAccount)

        val updatedAccount = initialAccount.copy(name = "Updated Name")
        testSubject.update(updatedAccount)

        assertThat(testSubject.findAll()).containsExactly(updatedAccount)
        assertThat(testSubject.findById(initialAccount.id)).isEqualTo(updatedAccount)
    }

    @Test
    fun `updateAll should replace all cached accounts and emit new list`() = runTest {
        val account1 = createFakeAccount(name = "Account 1")
        val account2 = createFakeAccount(name = "Account 2")
        val account3 = createFakeAccount(name = "Account 3")

        testSubject.update(account1)

        testSubject.updateAll(listOf(account2, account3))

        assertThat(testSubject.findAll()).containsExactly(account2, account3)
        assertThat(testSubject.findById(account1.id)).isNull()
        assertThat(testSubject.findById(account2.id)).isEqualTo(account2)
        assertThat(testSubject.findById(account3.id)).isEqualTo(account3)
    }

    @Test
    fun `delete should remove account from cache and emit updated list`() = runTest {
        val account1 = createFakeAccount(name = "Account 1")
        val account2 = createFakeAccount(name = "Account 2")

        testSubject.updateAll(listOf(account1, account2))

        testSubject.delete(account1.id)

        assertThat(testSubject.findAll()).containsExactly(account2)
        assertThat(testSubject.findById(account1.id)).isNull()
        assertThat(testSubject.findById(account2.id)).isEqualTo(account2)
    }

    @Test
    fun `deleteAll should clear all cached accounts and emit empty list`() = runTest {
        val account1 = createFakeAccount(name = "Account 1")
        val account2 = createFakeAccount(name = "Account 2")

        testSubject.updateAll(listOf(account1, account2))

        testSubject.deleteAll()

        assertThat(testSubject.findAll()).isEmpty()
        assertThat(testSubject.findById(account1.id)).isNull()
        assertThat(testSubject.findById(account2.id)).isNull()
    }

    private companion object Companion {
        fun createFakeAccount(
            id: AccountId = AccountIdFactory.create(),
            name: String = "Test",
        ): LegacyAccount {
            return LegacyAccount(
                id = id,
                name = name,
                email = "user@example.com",
                profile = ProfileDto(
                    id = id,
                    name = name,
                    color = -1,
                    avatar = AvatarDto(
                        accountId = id,
                        avatarType = AvatarTypeDto.MONOGRAM,
                        avatarMonogram = "NA",
                        avatarImageUri = null,
                        avatarIconName = null,
                    ),
                ),
                incomingServerSettings = ServerSettings(
                    type = "imap",
                    host = "host",
                    port = 993,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "user",
                    password = "pass",
                    clientCertificateAlias = null,
                ),
                outgoingServerSettings = ServerSettings(
                    type = "smtp",
                    host = "host",
                    port = 465,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "user",
                    password = "pass",
                    clientCertificateAlias = null,
                ),
                identities = emptyList(),
            )
        }
    }
}
