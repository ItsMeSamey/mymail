package app.smallthings.email.app.common.account.data

import app.cash.turbine.test
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.ExistingMailboxScopeChangeException
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultLegacyAccountManagerTest {

    private val accountStorage = FakeAccountLocalDataSource()
    private val accountCache = LegacyInMemoryAccountCache()
    private val accountDisplayOrderManager = FakeAccountDisplayOrderManager()
    private val accountFolderUpdater = FakeAccountFolderUpdater()
    private val testDispatcher = UnconfinedTestDispatcher()

    private val testSubject = DefaultLegacyAccountManager(
        accountStorage = accountStorage,
        accountCache = accountCache,
        accountDisplayOrderManager = accountDisplayOrderManager,
        accountFolderUpdater = accountFolderUpdater,
        backgroundDispatcher = testDispatcher,
    )

    @Test
    fun `bound account edits survive reload and expire on committed deletion`() = runTest(testDispatcher) {
        val account = createFakeAccount("Account")
        testSubject.createSync(account)
        val bound = checkNotNull(testSubject.bindAccount(account.id))
        accountStorage.onDelete = { error("Simulated delete failure") }
        assertFailure { testSubject.delete(account.id) }.isInstanceOf<IllegalStateException>()
        assertThat(bound.isCurrent()).isEqualTo(true)

        testSubject.updateSync(account.id) { it.copy(remoteSearchNumResults = 50) }
        testSubject.moveAccount(account.id, 0)
        val saved = checkNotNull(bound.updateSync { it.copy(archiveFolderId = 7L) })
        assertThat(saved.remoteSearchNumResults).isEqualTo(50)

        accountStorage.onDelete = {}
        testSubject.delete(account.id)
        testSubject.publishImportedAccount(saved.copy(), emptyMap())
        val writes = accountStorage.savedAccounts.size
        assertThat(bound.isCurrent()).isEqualTo(false)
        assertThat(bound.updateSync { error("Retired writer was called") }).isNull()
        assertThat(accountStorage.savedAccounts.size).isEqualTo(writes)
        val restored = checkNotNull(testSubject.bindAccount(account.id))
        assertThat(restored.updateSync { it.copy(archiveFolderId = 8L) }?.archiveFolderId).isEqualTo(8L)
    }

    @Test
    fun `failed overview choice keeps its stored revision and can be retried`() = runTest(testDispatcher) {
        val account = createFakeAccount("Overview").copy(showPictures = ShowPictures.NEVER)
        accountStorage.accounts += account
        val field = AccountOverviewChoiceField.SHOW_PICTURES
        val choices = testSubject.observeOverviewChoices(account.id)
        val before = checkNotNull(choices.first())

        accountStorage.onSave = { error("Synthetic storage rejection") }
        assertFailure { testSubject.saveOverviewChoiceSync(account.id, field, before[field], ShowPictures.ALWAYS.name) }
            .isInstanceOf<IllegalStateException>()
        check(accountStorage.getById(account.id)?.showPictures == ShowPictures.NEVER)
        check(choices.first()?.get(field) === before[field])
        assertThat(accountStorage.savedAccounts).isEmpty()

        accountStorage.onSave = { it }
        assertThat(testSubject.saveOverviewChoiceSync(account.id, field, before[field], ShowPictures.ALWAYS.name))
            .isEqualTo(true)
        val after = checkNotNull(choices.first())
        check(after[field] !== before[field])
        check(after.remoteSearchLimit === before.remoteSearchLimit)
        check(accountStorage.getById(account.id)?.showPictures == ShowPictures.ALWAYS)
    }

    @Test
    fun `overview choice ignores unrelated edits and rejects a completed field ABA`() = runTest(testDispatcher) {
        val account = createFakeAccount("Overview").copy(showPictures = ShowPictures.NEVER, remoteSearchNumResults = 25)
        accountStorage.accounts += account
        val field = AccountOverviewChoiceField.SHOW_PICTURES
        val choices = testSubject.observeOverviewChoices(account.id)
        val opened = checkNotNull(choices.first())
        testSubject.updateSync(account.id) {
            it.copy(remoteSearchNumResults = 50, profile = it.profile.copy(name = "New name"))
        }

        check(choices.first()?.get(field) === opened[field])
        assertThat(testSubject.saveOverviewChoiceSync(account.id, field, opened[field], ShowPictures.ALWAYS.name))
            .isEqualTo(true)
        val stored = checkNotNull(accountStorage.getById(account.id))
        assertThat(stored.profile.name).isEqualTo("New name")
        assertThat(stored.remoteSearchNumResults).isEqualTo(50)
        assertThat(stored.showPictures).isEqualTo(ShowPictures.ALWAYS)

        testSubject.updateSync(account.id) { it.copy(showPictures = ShowPictures.NEVER) }
        val writes = accountStorage.savedAccounts.size
        val reopened = checkNotNull(choices.first())
        check(reopened[field].value == opened[field].value && reopened[field] !== opened[field])
        assertThat(testSubject.saveOverviewChoiceSync(account.id, field, opened[field], ShowPictures.ALWAYS.name))
            .isEqualTo(false)
        assertThat(accountStorage.savedAccounts.size).isEqualTo(writes)
        assertThat(accountStorage.getById(account.id)?.showPictures).isEqualTo(ShowPictures.NEVER)
    }

    @Test
    fun `old overview choice cannot edit a replacement with the same account ID`() = runTest(testDispatcher) {
        val account = createFakeAccount("Original").copy(remoteSearchNumResults = 25)
        testSubject.createSync(account)
        val field = AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT
        val choices = testSubject.observeOverviewChoices(account.id)
        val opened = checkNotNull(choices.first())[field]
        testSubject.delete(account.id)
        assertThat(choices.first()).isNull()
        testSubject.createSync(createFakeAccount("Replacement", account.id).copy(remoteSearchNumResults = 25))
        val replacement = checkNotNull(choices.first())[field]
        check(replacement.value == opened.value && replacement !== opened)
        val writes = accountStorage.savedAccounts.size
        assertThat(testSubject.saveOverviewChoiceSync(account.id, field, opened, "50")).isEqualTo(false)
        assertThat(accountStorage.savedAccounts.size).isEqualTo(writes)
        assertThat(testSubject.saveOverviewChoiceSync(account.id, field, replacement, "50")).isEqualTo(true)
        assertThat(accountStorage.getById(account.id)?.remoteSearchNumResults).isEqualTo(50)
    }

    @Test
    fun `reject changing a saved mailbox without replacing its settings or publishing new credentials`() {
        val incoming = createFakeAccount("Bound account").incomingServerSettings.copy(
            type = "imap", host = "mail.example.invalid", port = 993, username = "synthetic-user",
            extra = mapOf("autoDetectNamespace" to "true"),
        )
        val account = createFakeAccount("Bound account").copy(
            incomingServerSettings = incoming, isFinishedSetup = true, oAuthState = "synthetic-old",
        )
        accountStorage.accounts.add(account)

        val replacements = listOf(
            incoming.copy(type = "pop3"),
            incoming.copy(host = "alias.example.invalid"),
            incoming.copy(port = 143),
            incoming.copy(username = "SYNTHETIC-USER"),
            incoming.copy(extra = mapOf("autoDetectNamespace" to "false")),
        )
        for (replacement in replacements) {
            assertFailure {
                testSubject.updateSync(account.id) {
                    it.copy(incomingServerSettings = replacement, oAuthState = "synthetic-new")
                }
            }.isInstanceOf<ExistingMailboxScopeChangeException>()
        }

        assertThat(testSubject.findById(account.id)).isEqualTo(account)
        assertThat(accountStorage.savedAccounts).isEmpty()
        assertThat(accountStorage.accounts).containsExactly(account)
    }

    @Test
    fun `a blank EXTERNAL username binds the certificate alias and mode to the mailbox`() {
        val account = createFakeAccount("Certificate mailbox").run {
            copy(
                incomingServerSettings = incomingServerSettings.copy(
                    type = "imap", username = "", authenticationType = AuthType.EXTERNAL,
                    clientCertificateAlias = "synthetic-original",
                ),
                isFinishedSetup = true,
            )
        }
        accountStorage.accounts.add(account)
        val current = account.incomingServerSettings

        for (replacement in listOf(
            current.copy(clientCertificateAlias = "synthetic-different"),
            current.copy(authenticationType = AuthType.PLAIN),
        )) {
            assertFailure {
                testSubject.updateSync(account.id) { it.copy(incomingServerSettings = replacement) }
            }.isInstanceOf<ExistingMailboxScopeChangeException>()
        }

        assertThat(testSubject.findById(account.id)).isEqualTo(account)
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `an explicit EXTERNAL authorization identity permits rotating the certificate`() {
        val account = createFakeAccount("Explicit certificate mailbox").run {
            copy(
                incomingServerSettings = incomingServerSettings.copy(
                    type = "imap", username = "synthetic-explicit", authenticationType = AuthType.EXTERNAL,
                    clientCertificateAlias = "synthetic-original",
                ),
                isFinishedSetup = true,
            )
        }
        accountStorage.accounts.add(account)
        val updatedSettings = account.incomingServerSettings.copy(clientCertificateAlias = "synthetic-replacement")

        val saved = testSubject.updateSync(account.id) { it.copy(incomingServerSettings = updatedSettings) }

        assertThat(saved?.incomingServerSettings).isEqualTo(updatedSettings)
        assertThat(accountStorage.savedAccounts.single().incomingServerSettings).isEqualTo(updatedSettings)
    }

    @Test
    fun `manual namespace prefixes remain exact even if the account is temporarily unfinished`() {
        val account = createFakeAccount("Pending removal").run {
            copy(
                isFinishedSetup = false,
                incomingServerSettings = incomingServerSettings.copy(
                    type = "imap", extra = mapOf("autoDetectNamespace" to "false"),
                ),
            )
        }
        accountStorage.accounts.add(account)

        assertFailure {
            testSubject.updateSync(account.id) {
                val changed = it.incomingServerSettings.copy(
                    extra = mapOf("autoDetectNamespace" to "false", "pathPrefix" to ""),
                )
                it.copy(incomingServerSettings = changed)
            }
        }.isInstanceOf<ExistingMailboxScopeChangeException>()

        assertThat(testSubject.findById(account.id)).isEqualTo(account)
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `new setup can persist its endpoint and finalize with same mailbox credential and client changes`() = runTest {
        val newAccount = createFakeAccount("New setup").run {
            copy(
                isFinishedSetup = false,
                incomingServerSettings = incomingServerSettings.copy(
                    type = "imap", host = "MAIL.example.invalid", port = 993, username = "synthetic-user",
                    extra = mapOf("autoDetectNamespace" to "true", "pathPrefix" to "inactive-old"),
                ),
            )
        }
        testSubject.create(newAccount)
        val before = checkNotNull(testSubject.findById(newAccount.id))
        val updatedSettings = before.incomingServerSettings.copy(
            host = "mail.example.invalid",
            connectionSecurity = ConnectionSecurity.STARTTLS_REQUIRED,
            authenticationType = AuthType.XOAUTH2,
            password = "synthetic-replacement",
            extra = mapOf(
                "autoDetectNamespace" to "true", "pathPrefix" to "inactive-new", "clientIdPresetKey" to "custom",
            ),
        )

        val updated = testSubject.update(newAccount.id) {
            it.copy(
                incomingServerSettings = updatedSettings, oAuthState = "synthetic-refreshed", isFinishedSetup = true,
            )
        }

        assertThat(updated?.isFinishedSetup).isEqualTo(true)
        assertThat(testSubject.findById(newAccount.id)?.incomingServerSettings).isEqualTo(updatedSettings)
        assertThat(testSubject.findById(newAccount.id)?.oAuthState).isEqualTo("synthetic-refreshed")
        assertThat(accountStorage.savedAccounts.size).isEqualTo(2)
    }

    @Test
    fun `failed imported account save does not publish it to the account cache`() = runTest {
        val account = createFakeAccount("Import").copy(isFinishedSetup = true)
        assertThat(testSubject.findAll()).isEmpty()
        accountStorage.onSave = { error("Synthetic commit failure") }

        assertFailure { testSubject.publishImportedAccount(account, emptyMap()) }
            .isInstanceOf<IllegalStateException>()
        assertThat(testSubject.findById(account.id)).isNull()
        assertThat(accountCache.findAll()).isEmpty()
        assertThat(accountStorage.accounts).isEmpty()
    }

    @Test
    fun `findAll should return cached accounts after the initial load`() {
        val account1 = createFakeAccount("Account 1")
        accountStorage.accounts.add(account1)
        testSubject.findAll()

        val result = testSubject.findAll()

        assertThat(result).containsExactly(account1)
        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `findAll should load from accountStorage and update cache when cache is empty`() {
        val account1 = createFakeAccount("Account 1")
        val account2 = createFakeAccount("Account 2")
        accountStorage.accounts.addAll(listOf(account1, account2))

        val result = testSubject.findAll()

        assertThat(result).containsExactly(account1, account2)
        assertThat(accountCache.findAll()).containsExactly(account1, account2)
        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `findAll should load empty storage only once`() {
        assertThat(testSubject.findAll()).isEmpty()
        assertThat(testSubject.findAll()).isEmpty()

        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `findById should not reload storage when an account is missing`() {
        val missingAccountId = AccountIdFactory.create()

        assertThat(testSubject.findById(missingAccountId)).isNull()
        assertThat(testSubject.findById(missingAccountId)).isNull()

        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `findById should return cached account after the initial load`() {
        val account1 = createFakeAccount("Account 1")
        accountStorage.accounts.add(account1)
        testSubject.findAll()

        val result = testSubject.findById(account1.id)

        assertThat(result).isEqualTo(account1)
        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `findById should return null when account is not found`() {
        val accountId = AccountIdFactory.create()

        val result = testSubject.findById(accountId)

        assertThat(result).isNull()
    }

    @Test
    fun `observeAll should load existing accounts before its first emission`() = runTest(testDispatcher) {
        // Arrange
        val finishedAccount = createFakeAccount("Finished Account").copy(isFinishedSetup = true)
        val unfinishedAccount = createFakeAccount("Unfinished Account")
        accountStorage.accounts.addAll(listOf(finishedAccount, unfinishedAccount))

        // Act and assert
        testSubject.observeAll().test {
            assertThat(awaitItem()).containsExactly(finishedAccount)
        }
        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `observeById should load existing account before its first emission`() = runTest(testDispatcher) {
        // Arrange
        val account = createFakeAccount("Existing Account")
        accountStorage.accounts.add(account)

        // Act and assert
        testSubject.observeById(account.id).test {
            assertThat(awaitItem()).isEqualTo(account)
        }
        assertThat(accountStorage.loadAllCalls).isEqualTo(1)
    }

    @Test
    fun `observeAll should emit setup finished accounts reactively`() = runTest(testDispatcher) {
        val finishedAccount = createFakeAccount("Finished Account").copy(isFinishedSetup = true)

        testSubject.observeAll().test {
            assertThat(awaitItem()).isEmpty()

            accountCache.update(finishedAccount)

            assertThat(awaitItem()).containsExactly(finishedAccount)
        }
    }

    @Test
    fun `observeById should emit account by ID reactively`() = runTest(testDispatcher) {
        val account = createFakeAccount("Account 1")

        testSubject.observeById(account.id).test {
            assertThat(awaitItem()).isNull()

            accountCache.update(account)

            assertThat(awaitItem()).isEqualTo(account)
        }
    }

    @Test
    fun `createSync should assign account number if unassigned and save to storage and cache`() {
        val unassignedAccount = createFakeAccount("Unassigned").copy(accountNumber = UNASSIGNED_ACCOUNT_NUMBER)

        testSubject.createSync(unassignedAccount)

        val savedAccount = accountCache.findById(unassignedAccount.id)
        assertThat(savedAccount?.accountNumber).isEqualTo(0)
        assertThat(accountStorage.savedAccounts).containsExactly(savedAccount)
    }

    @Test
    fun `createSync should cache the account as stored instead of as passed in`() {
        // Arrange
        val account = createFakeAccount("Account").copy(openPgpProvider = null)
        // Storage writes a missing provider as an empty string, like the preferences storage
        accountStorage.onSave = { it.copy(openPgpProvider = "") }

        // Act
        testSubject.createSync(account)

        // Assert
        assertThat(testSubject.findById(account.id)).isNotNull().prop(LegacyAccount::openPgpProvider).isEqualTo("")
    }

    @Test
    fun `createSync should reject an account that already exists`() {
        // Arrange
        val account = createFakeAccount("Account")
        accountStorage.accounts.add(account)

        // Act and assert
        assertFailure { testSubject.createSync(account.copy(name = "Renamed")) }
            .isInstanceOf<IllegalArgumentException>()
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `updateSync with transform should return null and save nothing when the account does not exist`() {
        val result = testSubject.updateSync(AccountIdFactory.create()) { it.copy(name = "Renamed") }

        assertThat(result).isNull()
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `updateSync with transform should apply it to the latest account and return the saved account`() {
        // Arrange
        val account = createFakeAccount("Account")
        accountStorage.accounts.add(account)
        testSubject.updateSync(account.id) { it.copy(oAuthState = "refreshed") }

        // Act
        val result = testSubject.updateSync(account.id) { it.copy(name = "Renamed") }

        // Assert
        assertThat(result).isNotNull().all {
            prop(LegacyAccount::name).isEqualTo("Renamed")
            prop(LegacyAccount::oAuthState).isEqualTo("refreshed")
        }
        assertThat(testSubject.findById(account.id)).isEqualTo(result)
    }

    @Test
    fun `updateSync with transform should not lose concurrent updates`() {
        // Arrange
        val account = createFakeAccount("Account").copy(messagesNotificationChannelVersion = 0)
        accountStorage.accounts.add(account)
        val executor = Executors.newFixedThreadPool(CONCURRENT_THREADS)

        // Act
        try {
            val futures = List(CONCURRENT_THREADS) {
                executor.submit {
                    repeat(UPDATES_PER_THREAD) {
                        testSubject.updateSync(account.id) {
                            it.copy(messagesNotificationChannelVersion = it.messagesNotificationChannelVersion + 1)
                        }
                    }
                }
            }
            futures.forEach { it.get(OTHER_THREAD_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        // Assert
        assertThat(testSubject.findById(account.id)).isNotNull()
            .prop(LegacyAccount::messagesNotificationChannelVersion).isEqualTo(CONCURRENT_THREADS * UPDATES_PER_THREAD)
    }

    @Test
    fun `updateSync with transform should reject a change of the account ID`() {
        // Arrange
        val account = createFakeAccount("Account")
        accountStorage.accounts.add(account)

        // Act and assert
        assertFailure { testSubject.updateSync(account.id) { it.copy(id = AccountIdFactory.create()) } }
            .isInstanceOf<IllegalArgumentException>()
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `update with transform should save the account`() = runTest(testDispatcher) {
        // Arrange
        val account = createFakeAccount("Account")
        accountStorage.accounts.add(account)

        // Act
        testSubject.update(account.id) { it.copy(name = "Renamed") }

        // Assert
        assertThat(accountStorage.savedAccounts.single().name).isEqualTo("Renamed")
    }

    @Test
    fun `create should save assigned account to storage and cache`() = runTest(testDispatcher) {
        val account = createFakeAccount("Assigned").copy(accountNumber = 5)

        testSubject.create(account)

        assertThat(accountCache.findById(account.id)).isEqualTo(account)
        assertThat(accountStorage.savedAccounts).containsExactly(account)
    }

    @Test
    fun `updateSync should reset existing folder limits when display count changes`() {
        val account = createFakeAccount("Account").copy(displayCount = 25)
        accountStorage.accounts.add(account)

        testSubject.updateSync(account.id) { it.copy(displayCount = 50) }

        assertThat(accountFolderUpdater.resets).containsExactly(account.id to 50)
        assertThat(accountStorage.savedAccounts.single().displayCount).isEqualTo(50)
    }

    @Test
    fun `updateSync should not hold the account lock while resetting folder limits`() {
        // Arrange
        val account = createFakeAccount("Account").copy(displayCount = 25)
        accountStorage.accounts.add(account)
        val executor = Executors.newSingleThreadExecutor()
        var accountFoundFromOtherThread: LegacyAccount? = null
        // Simulates a message database migration on another thread that reads the account
        accountFolderUpdater.onReset = {
            accountFoundFromOtherThread = executor.submit<LegacyAccount?> { testSubject.findById(account.id) }
                .get(OTHER_THREAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        try {
            // Act
            testSubject.updateSync(account.id) { it.copy(displayCount = 50) }
        } finally {
            executor.shutdownNow()
        }

        // Assert
        assertThat(accountFoundFromOtherThread).isNotNull().prop(LegacyAccount::displayCount).isEqualTo(50)
    }

    @Test
    fun `updateSync should not reset folder limits when display count is unchanged`() {
        val account = createFakeAccount("Account").copy(displayCount = 25)
        accountStorage.accounts.add(account)

        testSubject.updateSync(account.id) { it.copy(name = "Renamed") }

        assertThat(accountFolderUpdater.resets).isEmpty()
    }

    @Test
    fun `createSync should not reset folder limits for a new account`() {
        val account = createFakeAccount("New").copy(displayCount = 50)

        testSubject.createSync(account)

        assertThat(accountFolderUpdater.resets).isEmpty()
    }

    @Test
    fun `moveAccount should delegate to accountDisplayOrderManager and reload cache`() {
        val account1 = createFakeAccount("Account 1")
        val account2 = createFakeAccount("Account 2")
        accountStorage.accounts.addAll(listOf(account2, account1))

        testSubject.moveAccount(account1.id, 1)

        assertThat(accountDisplayOrderManager.movedAccountId).isEqualTo(account1.id)
        assertThat(accountDisplayOrderManager.movedNewPosition).isEqualTo(1)
        assertThat(accountCache.findAll()).containsExactly(account2, account1)
    }

    @Test
    fun `delete should remove account from storage and cache`() {
        val account1 = createFakeAccount("Account 1")
        accountStorage.save(account1)
        accountCache.update(account1)

        testSubject.delete(account1.id)

        assertThat(accountCache.findById(account1.id)).isNull()
        assertThat(accountStorage.deletedAccountIds).containsExactly(account1.id)
    }

    private companion object Companion {
        const val OTHER_THREAD_TIMEOUT_SECONDS = 5L
        const val CONCURRENT_THREADS = 4
        const val UPDATES_PER_THREAD = 50

        fun createFakeAccount(
            name: String,
            id: AccountId = AccountIdFactory.create(),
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

    private class FakeAccountFolderUpdater : AccountFolderUpdater {
        val resets = mutableListOf<Pair<AccountId, Int>>()
        var onReset: () -> Unit = {}

        override fun resetVisibleLimits(accountId: AccountId, visibleLimit: Int) {
            resets.add(accountId to visibleLimit)
            onReset()
        }
    }

    @Test
    fun `failed storage save releases the account lock and preserves the published account`() {
        val account = createFakeAccount("Press fixture")
        accountStorage.accounts.add(account)
        val original = checkNotNull(testSubject.findById(account.id))
        accountStorage.onSave = { error("Synthetic save failure") }
        assertFailure { testSubject.updateSync(account.id) { it.copy(isFinishedSetup = !it.isFinishedSetup) } }
            .isInstanceOf<IllegalStateException>()
        // A leaked lock could be re-entered on the writer. Read from a different thread.
        val reader = Executors.newSingleThreadExecutor()
        try {
            val published = reader.submit<LegacyAccount?> { testSubject.tryGetLoadedAccount(account.id) }
            check(published.get(3, TimeUnit.SECONDS) === original)
        } finally {
            reader.shutdownNow()
        }
        assertThat(accountStorage.savedAccounts).isEmpty()
    }

    @Test
    fun `speculative account access skips cold storage and an in-flight save`() {
        val account = createFakeAccount("Press fixture")
        accountStorage.accounts.add(account)
        assertThat(testSubject.tryGetLoadedAccount(account.id)).isNull()
        assertThat(accountStorage.loadAllCalls).isEqualTo(0)
        testSubject.findById(account.id)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        accountStorage.onSave = {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            it
        }
        val workers = Executors.newFixedThreadPool(2)
        try {
            val save = workers.submit<LegacyAccount?> {
                testSubject.updateSync(account.id) { it.copy(isFinishedSetup = !it.isFinishedSetup) }
            }
            check(entered.await(3, TimeUnit.SECONDS))
            val during = workers.submit<LegacyAccount?> { testSubject.tryGetLoadedAccount(account.id) }
            assertThat(during.get(3, TimeUnit.SECONDS)).isNull()
            release.countDown()
            val saved = checkNotNull(save.get(3, TimeUnit.SECONDS))
            check(testSubject.tryGetLoadedAccount(account.id) === saved)
            testSubject.delete(account.id)
            assertThat(testSubject.tryGetLoadedAccount(account.id)).isNull()
        } finally {
            release.countDown()
            workers.shutdownNow()
        }
    }

    private class FakeAccountLocalDataSource : AccountLocalDataSource {
        val accounts = mutableListOf<LegacyAccount>()
        val savedAccounts = mutableListOf<LegacyAccount>()
        val deletedAccountIds = mutableListOf<AccountId>()
        var loadAllCalls = 0
            private set
        var onDelete: () -> Unit = {}
        var onSave: (LegacyAccount) -> LegacyAccount = { it }

        override fun loadAll(): List<LegacyAccount> {
            loadAllCalls++
            return accounts.toList()
        }

        override fun getById(accountId: AccountId): LegacyAccount? {
            return accounts.find { it.id == accountId }
        }

        override fun save(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
            val saved = onSave(account)
            savedAccounts.add(account)
            accounts.removeAll { it.id == account.id }
            accounts.add(saved)
        }

        override fun delete(accountId: AccountId) {
            onDelete()
            deletedAccountIds.add(accountId)
            accounts.removeAll { it.id == accountId }
        }
    }

    private class FakeAccountDisplayOrderManager : AccountDisplayOrderManager {
        var movedAccountId: AccountId? = null
        var movedNewPosition: Int? = null

        override fun moveToPosition(accountId: AccountId, newPosition: Int) {
            movedAccountId = accountId
            movedNewPosition = newPosition
        }
    }
}
