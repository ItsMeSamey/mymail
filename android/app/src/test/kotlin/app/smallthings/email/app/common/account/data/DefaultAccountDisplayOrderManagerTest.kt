package app.smallthings.email.app.common.account.data

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.edit.domain.usecase.GetAccountState
import app.smallthings.email.compat.feature.account.edit.domain.usecase.LoadAccountState
import app.smallthings.email.compat.feature.account.edit.domain.usecase.SaveServerSettings
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.validation.domain.usecase.ValidateServerSettings
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.storage.DefaultStorageProvider
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler
import app.smallthings.email.feature.account.storage.LegacyAvatarDtoStorageHandler
import app.smallthings.email.feature.account.storage.LegacyProfileDtoStorageHandler
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.legacy.account.AccountServerSettingsUpdater
import app.smallthings.email.legacy.account.AccountStateLoader
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Test
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment

class DefaultAccountDisplayOrderManagerTest {

    private val fakeStorageProvider = FakeStorageProvider()

    @Test
    fun `moveToPosition should reorder account and commit to storage when account exists and new position is valid`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()
        val accountId3 = AccountIdFactory.create()

        val initialUuids = "$accountId1,$accountId2,$accountId3"
        val fakeStorage = FakeStorage(mapOf("accountUuids" to initialUuids))
        val testSubject = createTestSubject(fakeStorage)

        // Move accountId1 (from index 0) to index 2
        testSubject.moveToPosition(accountId1, 2)

        val expectedUuids = "$accountId2,$accountId3,$accountId1"
        assertThat(fakeStorageProvider.committedValues["accountUuids"]).isEqualTo(expectedUuids)
        assertThat(fakeStorageProvider.commitCalls).isEqualTo(1)
    }

    @Test
    fun `moveToPosition should handle moving account to position 0`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()
        val accountId3 = AccountIdFactory.create()

        val initialUuids = "$accountId1,$accountId2,$accountId3"
        val fakeStorage = FakeStorage(mapOf("accountUuids" to initialUuids))
        val testSubject = createTestSubject(fakeStorage)

        // Move accountId3 (from index 2) to index 0
        testSubject.moveToPosition(accountId3, 0)

        val expectedUuids = "$accountId3,$accountId1,$accountId2"
        assertThat(fakeStorageProvider.committedValues["accountUuids"]).isEqualTo(expectedUuids)
        assertThat(fakeStorageProvider.commitCalls).isEqualTo(1)
    }

    @Test
    fun `moveToPosition should do nothing when accountId is not in accountUuids`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()
        val missingAccountId = AccountIdFactory.create()

        val initialUuids = "$accountId1,$accountId2"
        val fakeStorage = FakeStorage(mapOf("accountUuids" to initialUuids))
        val testSubject = createTestSubject(fakeStorage)

        testSubject.moveToPosition(missingAccountId, 1)

        assertThat(fakeStorageProvider.committedValues["accountUuids"]).isNull()
        assertThat(fakeStorageProvider.commitCalls).isEqualTo(0)
    }

    @Test
    fun `moveToPosition should do nothing when newPosition equals current position`() {
        val accountId1 = AccountIdFactory.create()
        val accountId2 = AccountIdFactory.create()

        val initialUuids = "$accountId1,$accountId2"
        val fakeStorage = FakeStorage(mapOf("accountUuids" to initialUuids))
        val testSubject = createTestSubject(fakeStorage)

        // Move accountId1 to index 0 (its current index)
        testSubject.moveToPosition(accountId1, 0)

        assertThat(fakeStorageProvider.committedValues["accountUuids"]).isNull()
        assertThat(fakeStorageProvider.commitCalls).isEqualTo(0)
    }

    private fun createTestSubject(storage: Storage): DefaultAccountDisplayOrderManager {
        fakeStorageProvider.storageInstance = storage
        return DefaultAccountDisplayOrderManager(storageProvider = fakeStorageProvider)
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
            return this
        }

        override fun commit(): Boolean {
            storageProvider.commitCalls++
            storageProvider.committedValues.putAll(values)
            return true
        }
    }

    private class FakeStorageProvider : StorageProvider {
        lateinit var storageInstance: Storage
        val committedValues = mutableMapOf<String, String?>()
        var commitCalls = 0

        override val storage: Storage get() = storageInstance
        override fun createStorageEditor(): StorageEditor = FakeStorageEditor(this)
    }
}

/**
 * Runs [LegacyAccountLocalDataSource] against the real preferences database to verify that reading from the cached
 * storage snapshot returns the latest values and that nothing is lost on disk.
 */
class LegacyAccountLocalDataSourceStorageTest : RobolectricTest() {

    private val logger = TestLogger()

    private val storageProvider = createStorageProvider()
    private val testSubject = createTestSubject(storageProvider)

    @Test
    fun `getById should return the latest saved values`() {
        val account = createAccount()

        testSubject.save(account.copy(lastSyncTime = 1L))
        testSubject.save(account.copy(lastSyncTime = 2L))

        assertThat(testSubject.getById(account.id)).isNotNull()
            .prop(LegacyAccount::lastSyncTime).isEqualTo(2L)
    }

    @Test
    fun `getById should return account values written by another editor`() {
        val account = createAccount()
        testSubject.save(account)

        storageProvider.createStorageEditor()
            .putLong("${account.id}.lastSyncTime", 42L)
            .commit()

        assertThat(testSubject.getById(account.id)).isNotNull()
            .prop(LegacyAccount::lastSyncTime).isEqualTo(42L)
    }

    @Test
    fun `saved values should be loaded after a restart`() {
        val account = createAccount()
        testSubject.save(account.copy(lastSyncTime = 1L))
        testSubject.save(account.copy(lastSyncTime = 2L))

        val restartedTestSubject = createTestSubject(createStorageProvider())

        assertThat(restartedTestSubject.loadAll().map { it.id }).containsExactly(account.id)
        assertThat(restartedTestSubject.getById(account.id)).isNotNull()
            .prop(LegacyAccount::lastSyncTime).isEqualTo(2L)
    }

    @Test
    fun `unfinished account removal ticket survives restart and is cleared for UUID reuse`() {
        val original = createAccount().copy(isFinishedSetup = false)
        testSubject.save(original)
        val ticketKey = "${original.id}.removalId"
        storageProvider.createStorageEditor().putString(ticketKey, "synthetic-original-ticket").commit()

        val reopened = createTestSubject(createStorageProvider())
        val recovered = requireNotNull(reopened.getById(original.id))
        assertThat(recovered.isFinishedSetup).isEqualTo(false)
        reopened.delete(original.id)
        assertThat(createStorageProvider().storage.getStringOrNull(ticketKey)).isNull()
        // Save the reloaded model after clearing storage to prove the ticket made the round trip.
        reopened.save(recovered)
        assertThat(createStorageProvider().storage.getStringOrNull(ticketKey)).isEqualTo("synthetic-original-ticket")
        reopened.delete(original.id)
        reopened.save(original.copy(isFinishedSetup = true))
        assertThat(createStorageProvider().storage.getStringOrNull(ticketKey)).isNull()
    }

    @Test
    fun `saving an account should keep values written by another editor`() {
        val account = createAccount()
        testSubject.save(account)

        storageProvider.createStorageEditor()
            .putString("otherKey", "otherValue")
            .commit()
        testSubject.save(account.copy(lastSyncTime = 1L))

        val restartedStorageProvider = createStorageProvider()
        assertThat(restartedStorageProvider.storage.getStringOrNull("otherKey")).isEqualTo("otherValue")
        assertThat(createTestSubject(restartedStorageProvider).getById(account.id)).isNotNull()
            .prop(LegacyAccount::lastSyncTime).isEqualTo(1L)
    }

    @Test
    fun `deleted account should be gone after a restart`() {
        val account = createAccount()
        val otherAccount = createAccount()
        testSubject.save(account)
        testSubject.save(otherAccount)

        testSubject.delete(account.id)

        val restartedTestSubject = createTestSubject(createStorageProvider())
        assertThat(restartedTestSubject.getById(account.id)).isNull()
        assertThat(restartedTestSubject.loadAll().map { it.id }).containsExactly(otherAccount.id)
    }

    @Test
    fun `legacy privacy is committed before load and cannot follow later global changes`() {
        val original = createAccount().copy(
            oAuthState = "opaque-auth-state",
            incomingServerSettings = createServerSettings("imap", 993).copy(
                extra = mapOf("clientIdPresetKey" to "default", "unrelated" to "preserved"),
            ),
        )
        testSubject.save(original)
        storageProvider.createStorageEditor()
            .remove("${original.id}.hideUserAgent")
            .remove("${original.id}.hideTimeZone")
            .putString("${original.id}.incomingServerSettings",
                ServerSettingsDtoSerializer().serialize(original.incomingServerSettings))
            .putBoolean("hideUserAgent", true)
            .putBoolean("hideTimeZone", true)
            .putString("client_id_preset_key", "thunderbird_desktop")
            .commit()

        val initialized = requireNotNull(testSubject.getById(original.id))
        assertThat(initialized.isHideUserAgent).isEqualTo(true)
        assertThat(initialized.isHideTimeZone).isEqualTo(true)
        assertThat(initialized.incomingServerSettings.extra["clientIdPresetKey"]).isEqualTo("thunderbird_desktop")
        assertThat(initialized.incomingServerSettings.extra["unrelated"]).isEqualTo("preserved")
        assertThat(initialized.oAuthState).isEqualTo(original.oAuthState)
        assertThat(initialized.outgoingServerSettings).isEqualTo(original.outgoingServerSettings)

        storageProvider.createStorageEditor()
            .putBoolean("hideUserAgent", false).putBoolean("hideTimeZone", false)
            .putString("client_id_preset_key", "thunderbird_mobile").commit()
        val restarted = requireNotNull(createTestSubject(createStorageProvider()).getById(original.id))
        assertThat(restarted.isHideUserAgent).isEqualTo(true)
        assertThat(restarted.isHideTimeZone).isEqualTo(true)
        assertThat(restarted.incomingServerSettings.extra).isEqualTo(initialized.incomingServerSettings.extra)
    }

    @Test
    fun `explicit mailbox policy and custom OAuth fields survive another mailbox initialization`() {
        val custom = createAccount().copy(
            isHideUserAgent = false, isHideTimeZone = true,
            incomingServerSettings = createServerSettings("pop3", 995).copy(extra = mapOf(
                "clientIdPresetKey" to "custom",
                "clientIdCustomName" to "Private Mail", "clientIdCustomVersion" to "1",
                "clientIdOauthClientId" to "registered-client",
                "clientIdOauthRedirectUri" to "app.test:/callback",
            )),
        )
        val inherited = createAccount()
        testSubject.save(custom)
        testSubject.save(inherited)
        storageProvider.createStorageEditor()
            .remove("${inherited.id}.hideUserAgent").remove("${inherited.id}.hideTimeZone")
            .putBoolean("hideUserAgent", true).putBoolean("hideTimeZone", false).commit()
        testSubject.loadAll()
        val actualCustom = requireNotNull(testSubject.getById(custom.id))
        val actualInherited = requireNotNull(testSubject.getById(inherited.id))
        assertThat(actualCustom.isHideUserAgent).isEqualTo(false)
        assertThat(actualCustom.isHideTimeZone).isEqualTo(true)
        assertThat(actualCustom.incomingServerSettings.extra).isEqualTo(custom.incomingServerSettings.extra)
        assertThat(actualInherited.isHideUserAgent).isEqualTo(true)
        assertThat(actualInherited.isHideTimeZone).isEqualTo(false)
        testSubject.save(actualCustom.copy(isHideTimeZone = false))
        assertThat(testSubject.getById(inherited.id)).isEqualTo(actualInherited)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `custom client identity saves and reopens without changing the endpoint`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val base = createAccount()
            val original = base.copy(
                isFinishedSetup = true,
                incomingServerSettings = base.incomingServerSettings.copy(
                    host = "imap.example.invalid",
                    extra = ImapStoreSettings.createExtra(
                        autoDetectNamespace = false,
                        pathPrefix = "Mailbox",
                        useCompression = false,
                        sendClientInfo = false,
                    ),
                ),
            )
            testSubject.save(original)
            val accountManager = DefaultLegacyAccountManager(
                accountStorage = testSubject,
                accountCache = LegacyInMemoryAccountCache(),
                accountDisplayOrderManager = mock(),
                backgroundDispatcher = dispatcher,
            )
            val staged = InMemoryAccountStateRepository()
            val edit = ModifyIncomingServerSettingsViewModel(
                accountId = original.id,
                accountStateLoader = LoadAccountState(AccountStateLoader(accountManager, dispatcher), staged),
                accountStateRepository = staged,
            )
            val editEffects = mutableListOf<IncomingServerSettingsContract.Effect>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { edit.collectEffects { editEffects += it } }
            edit.event(IncomingServerSettingsContract.Event.LoadAccountState)
            advanceUntilIdle()
            edit.event(IncomingServerSettingsContract.Event.ImapClientIdPresetChanged(ClientIdPresets.CUSTOM_KEY))
            edit.event(IncomingServerSettingsContract.Event.ImapClientIdCustomNameChanged("  Synthetic Client  "))
            edit.event(IncomingServerSettingsContract.Event.ImapClientIdCustomVersionChanged("  4.2  "))
            edit.event(IncomingServerSettingsContract.Event.ImapSendClientInfoChanged(true))
            edit.event(IncomingServerSettingsContract.Event.OnNextClicked)
            advanceUntilIdle()
            assertThat(editEffects).containsExactly(IncomingServerSettingsContract.Effect.NavigateNext)
            val pending = requireNotNull(staged.getState().incomingServerSettings)
            val updater = AccountServerSettingsUpdater(accountManager, dispatcher)
            assertThat(updater.checkIncomingMailboxScope(original.id, pending)).isNull()

            // The production validation use case dispatches to this fake IMAP transport. No socket is opened.
            val checked = mutableListOf<ServerSettings>()
            val operation = requireNotNull(staged.bindServerOperation(staged.getState()))
            val validation = ValidateServerSettings(
                imapValidator = { settings, authorization ->
                    assertThat(authorization).isEqualTo(operation)
                    checked += settings
                    ServerSettingsValidationResult.Success
                },
                pop3Validator = { _, _ -> error("Unexpected POP3 validation") },
                smtpValidator = { _, _ -> error("Unexpected SMTP validation") },
                coroutineDispatcher = dispatcher,
            )
            assertThat(validation.execute(pending, operation)).isEqualTo(ServerSettingsValidationResult.Success)
            assertThat(checked).containsExactly(pending)
            val validated = checked.single()
            assertThat(validated.copy(extra = emptyMap())).isEqualTo(original.incomingServerSettings.copy(extra = emptyMap()))
            assertThat(validated.pathPrefix).isEqualTo(original.incomingServerSettings.pathPrefix)
            assertThat(validated.clientIdPresetKey).isEqualTo(ClientIdPresets.CUSTOM_KEY)
            assertThat(validated.clientIdCustomName).isEqualTo("Synthetic Client")
            assertThat(validated.clientIdCustomVersion).isEqualTo("4.2")
            assertThat(requireNotNull(testSubject.getById(original.id)).incomingServerSettings.clientIdCustomName).isNull()

            val save = SaveIncomingServerSettingsViewModel(original.id, SaveServerSettings(GetAccountState(staged), updater))
            val saveEffects = mutableListOf<SaveServerSettingsContract.Effect>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { save.collectEffects { saveEffects += it } }
            save.event(SaveServerSettingsContract.Event.SaveServerSettings)
            advanceUntilIdle()
            assertThat(save.state.value.error).isNull()
            assertThat(saveEffects).containsExactly(SaveServerSettingsContract.Effect.NavigateNext)

            val reopenedStorage = createTestSubject(createStorageProvider())
            val persisted = requireNotNull(reopenedStorage.getById(original.id))
            assertThat(persisted.incomingServerSettings.copy(extra = emptyMap()))
                .isEqualTo(original.incomingServerSettings.copy(extra = emptyMap()))
            assertThat(persisted.incomingServerSettings.pathPrefix).isEqualTo(original.incomingServerSettings.pathPrefix)
            assertThat(persisted.outgoingServerSettings).isEqualTo(original.outgoingServerSettings)
            assertThat(persisted.isSendClientInfoEnabled).isEqualTo(true)
            val reopenedManager = DefaultLegacyAccountManager(
                accountStorage = reopenedStorage,
                accountCache = LegacyInMemoryAccountCache(),
                accountDisplayOrderManager = mock(),
                backgroundDispatcher = dispatcher,
            )
            val reopenedState = InMemoryAccountStateRepository()
            val reopened = ModifyIncomingServerSettingsViewModel(
                accountId = original.id,
                accountStateLoader = LoadAccountState(AccountStateLoader(reopenedManager, dispatcher), reopenedState),
                accountStateRepository = reopenedState,
            )
            reopened.event(IncomingServerSettingsContract.Event.LoadAccountState)
            advanceUntilIdle()
            assertThat(persisted.incomingServerSettings.clientIdPresetKey).isEqualTo(ClientIdPresets.CUSTOM_KEY)
            assertThat(persisted.incomingServerSettings.clientIdCustomName).isEqualTo("Synthetic Client")
            assertThat(persisted.incomingServerSettings.clientIdCustomVersion).isEqualTo("4.2")
            assertThat(reopened.state.value.imapClientIdPresetKey).isEqualTo(ClientIdPresets.CUSTOM_KEY)
            assertThat(reopened.state.value.imapClientIdCustomName.value).isEqualTo("Synthetic Client")
            assertThat(reopened.state.value.imapClientIdCustomVersion.value).isEqualTo("4.2")
            assertThat(reopened.state.value.imapSendClientInfo).isEqualTo(true)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `failed privacy initialization commit never returns an unpersisted account`() {
        val account = createAccount()
        testSubject.save(account)
        storageProvider.createStorageEditor()
            .remove("${account.id}.hideUserAgent").remove("${account.id}.hideTimeZone").commit()
        val failingProvider = object : StorageProvider by storageProvider {
            override fun createStorageEditor(): StorageEditor =
                object : StorageEditor by storageProvider.createStorageEditor() {
                    override fun commit(): Boolean = false
                }
        }
        assertFailure { createTestSubject(failingProvider).getById(account.id) }
            .hasMessage("Failed to initialize account privacy settings")
        assertThat(storageProvider.storage.contains("${account.id}.hideUserAgent")).isEqualTo(false)
        assertThat(storageProvider.storage.contains("${account.id}.hideTimeZone")).isEqualTo(false)
    }

    private fun createStorageProvider(): StorageProvider {
        return DefaultStorageProvider(LegacyMailStoragePersister(RuntimeEnvironment.getApplication(), logger))
    }

    private fun createTestSubject(storageProvider: StorageProvider): LegacyAccountLocalDataSource {
        return LegacyAccountLocalDataSource(
            storageProvider = storageProvider,
            accountStorageHandler = LegacyAccountStorageHandler(
                serverSettingsDtoSerializer = ServerSettingsDtoSerializer(),
                profileDtoStorageHandler = LegacyProfileDtoStorageHandler(LegacyAvatarDtoStorageHandler()),
                logger = logger,
            ),
            accountDefaultsProvider = PassThroughAccountDefaultsProvider(),
        )
    }

    private class PassThroughAccountDefaultsProvider : AccountDefaultsProvider {
        override fun applyDefaults(account: LegacyAccount): LegacyAccount = account
        override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount = account
    }

    private companion object {
        fun createAccount(id: AccountId = AccountIdFactory.create()): LegacyAccount {
            return LegacyAccount(
                id = id,
                name = "Account",
                email = "user@example.com",
                profile = ProfileDto(
                    id = id,
                    name = "Account",
                    color = -1,
                    avatar = AvatarDto(
                        accountId = id,
                        avatarType = AvatarTypeDto.MONOGRAM,
                        avatarMonogram = "AC",
                        avatarImageUri = null,
                        avatarIconName = null,
                    ),
                ),
                incomingServerSettings = createServerSettings("imap", 993),
                outgoingServerSettings = createServerSettings("smtp", 465),
                identities = emptyList(),
                accountNumber = 1,
            )
        }

        fun createServerSettings(type: String, port: Int) = ServerSettings(
            type = type,
            host = "$type.example.com",
            port = port,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )
    }
}
