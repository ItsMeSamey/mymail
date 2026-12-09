package app.smallthings.email.legacy.preferences

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.compat.legacy.di.DI.get
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.first
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.account.FakeStorageBackedAccountManager
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

import com.eygraber.uri.Uri as KmpUri
import com.eygraber.uri.toKmpUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingSetFlag
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.mailstore.SendState
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.mailstore.folder.OutboxFolderStorage
import app.smallthings.email.legacy.storage.messages.LegacyMailMessageStore
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AccountSettingsWriterTest : LegacyMailRobolectricTest() {
    private val accountManagerModule = module {
        single<SpecialLocalFoldersCreator> {
            mock<SpecialLocalFoldersCreator>().also { creator ->
                whenever(creator.prepareNewAccount(any())).thenAnswer { it.getArgument<LegacyAccount>(0) }
            }
        }
        single<ImportedAccountPublisher> { publisherFor(get(), get()) }
        single<LegacyAccountManager> {
            CachingAccountManager(
                FakeStorageBackedAccountManager(
                    storageProvider = get<StorageProvider>(),
                    accountStorageHandler = get<AccountStorageHandler>(),
                    accountDefaultsProvider = get<AccountDefaultsProvider>(),
                ),
            )
        }
    }

    @Before
    fun setUp() {
        loadKoinModules(accountManagerModule)
    }

    @Test
    fun `write makes imported account visible to an already loaded manager`() = runTest {
        // Arrange
        val accountManager = get<LegacyAccountManager>()
        assertThat(accountManager.findAll().size).isEqualTo(0)
        val accountId = AccountIdFactory.of(UUID.randomUUID().toString())
        val testSubject = get<AccountSettingsWriter>()
        val account = createValidatedAccount(accountId)

        // Act
        val result = testSubject.write(account)

        // Assert
        assertThat(result.second.uuid).isEqualTo(accountId.toString())
        val cachedAccount = accountManager.findById(accountId)
        assertThat(cachedAccount).isNotNull()
        assertThat(cachedAccount?.profile?.name).isEqualTo("Imported")
        assertThat(accountManager.observeAll().first().single().id).isEqualTo(accountId)
        assertThat(get<StorageProvider>().storage.getStringOrNull("accountUuids").orEmpty())
            .contains(accountId.toString())
    }

    @Test
    fun `import applies the fixed defaults to the new account and retains editable options`() = runTest {
        val id = AccountIdFactory.create()
        val legacySettings = mapOf(
            "markMessageAsReadOnView" to "false",
            "markMessageAsReadOnDelete" to "false",
            "syncRemoteDeletions" to "false",
            "uploadSentMessages" to "false",
            "displayCount" to "25",
            "alwaysShowCcBcc" to "true",
            "maximumPolledMessageAge" to "7",
            "idleRefreshMinutes" to "6",
            "deletePolicy" to "0",
            "messageFormat" to "AUTO",
            "automaticCheckIntervalMinutes" to "30",
            "quoteStyle" to "HEADER",
            "quotePrefix" to "| ",
            "defaultQuotedTextShown" to "false",
            "replyAfterQuote" to "true",
            "stripSignature" to "false",
            "messageReadReceipt" to "true",
        )
        val validated = AccountSettingsDescriptions.validate(Settings.VERSION, legacySettings, true)
        assertThat(validated["maximumPolledMessageAge"]).isEqualTo(7)
        assertThat(validated["displayCount"]).isEqualTo(25)
        assertThat(validated["alwaysShowCcBcc"]).isEqualTo(true)
        assertThat(validated["quotePrefix"]).isEqualTo("| ")
        assertThat(validated["defaultQuotedTextShown"]).isEqualTo(false)
        assertThat(validated["replyAfterQuote"]).isEqualTo(true)
        assertThat(validated["stripSignature"]).isEqualTo(false)
        assertThat(validated["messageReadReceipt"]).isEqualTo(true)
        val account = createValidatedAccount(id).copy(settings = validated)

        get<AccountSettingsWriter>().write(account)

        val imported = requireNotNull(get<LegacyAccountManager>().findById(id))
        assertThat(imported.isMarkMessageAsReadOnView).isEqualTo(true)
        assertThat(imported.isMarkMessageAsReadOnDelete).isEqualTo(true)
        assertThat(imported.isSyncRemoteDeletions).isEqualTo(false)
        assertThat(imported.isUploadSentMessages).isEqualTo(false)
        assertThat(imported.idleRefreshMinutes).isEqualTo(24)
        assertThat(imported.deletePolicy).isEqualTo(DeletePolicy.ON_DELETE)
        assertThat(imported.messageFormat).isEqualTo(MessageFormat.HTML)
        assertThat(imported.automaticCheckIntervalMinutes).isEqualTo(30)
        assertThat(imported.quoteStyle).isEqualTo(QuoteStyle.HEADER)
        val storage = get<StorageProvider>().storage
        assertThat(storage.getStringOrNull("$id.markMessageAsReadOnView")).isEqualTo("true")
        assertThat(storage.getStringOrNull("$id.maximumPolledMessageAge")).isEqualTo("-1")
        assertThat(storage.getStringOrNull("$id.displayCount")).isEqualTo("0")
        assertThat(storage.getStringOrNull("$id.alwaysShowCcBcc")).isEqualTo("false")
        assertThat(storage.getStringOrNull("$id.quotePrefix")).isEqualTo(">")
        assertThat(storage.getStringOrNull("$id.defaultQuotedTextShown")).isEqualTo("true")
        assertThat(storage.getStringOrNull("$id.replyAfterQuote")).isEqualTo("false")
        assertThat(storage.getStringOrNull("$id.stripSignature")).isEqualTo("true")
        assertThat(storage.getStringOrNull("$id.messageReadReceipt")).isEqualTo("false")
    }

    @Test
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `import with an unpublished current store retains cached mail and pending jobs`() = runTest {
        val id = AccountIdFactory.create()
        val manager = get<LegacyAccountManager>()
        val provider = get<LocalStoreProvider>()
        val uid = "17"
        val subject = "Preserved mail"
        val body = "Preserved message body."
        val (inboxId, outboxMessageId, pendingCommandId) = provider.withUnpublishedStore(id) { store ->
            val files = get<StorageFilesProviderFactory>().createStorageFilesProvider(id)
            val messages = LegacyMailMessageStore(store.database, files, get(), get(), id, get())
            val inbox = messages.createFolders(listOf(CreateFolderInfo(
                serverId = "INBOX",
                name = "Inbox",
                type = FolderType.INBOX,
                settings = FolderSettings(
                    visibleLimit = 25, isVisible = true, isSyncEnabled = true,
                    isNotificationsEnabled = false, isPushEnabled = false, inTopGroup = false,
                ),
            ))).single()
            val mail = MimeMessage().apply {
                this.subject = subject
                setFrom(Address("sender@example.test"))
                MimeMessageHelper.setBody(this, TextBody(body))
            }
            val data = get<SaveMessageDataCreator>().createSaveMessageData(mail, MessageDownloadState.FULL)
            messages.saveRemoteMessage(inbox, uid, data)
            val outbox = OutboxFolderStorage.getOrCreate(store, createIfMissing = true)
            val queued = messages.saveLocalMessage(outbox, data)
            store.outboxStateRepository.initializeOutboxState(queued)
            store.addPendingCommand(PendingSetFlag.create(inbox, true, Flag.SEEN, listOf(uid)))
            Triple(inbox, queued, store.pendingCommands.single().databaseId)
        }
        assertThat(manager.findById(id)).isNull()
        val account = createValidatedAccount(id).copy(
            settings = AccountSettingsDescriptions.validate(
                Settings.VERSION, mapOf("syncRemoteDeletions" to "false", "uploadSentMessages" to "false"), true,
            ),
        )

        avatarWriter(manager, RecordingImportedAvatarRepository(), localFoldersCreator = realLocalFoldersCreator(manager))
            .write(account)

        val imported = requireNotNull(manager.findById(id))
        assertThat(imported.isSyncRemoteDeletions).isEqualTo(false)
        assertThat(imported.isUploadSentMessages).isEqualTo(false)
        val store = provider.getInstance(id)
        val folder = store.getFolder(inboxId)
        val cached = requireNotNull(folder.getMessage(uid))
        folder.fetch(listOf(cached), FetchProfile().apply { add(FetchProfile.Item.BODY) }, null)
        assertThat(cached.subject).isEqualTo(subject)
        assertThat(MessageExtractor.getTextFromPart(cached)).isEqualTo(body)
        assertThat(store.outboxStateRepository.getOutboxState(outboxMessageId).sendState).isEqualTo(SendState.READY)
        val pending = store.pendingCommands.single() as PendingSetFlag
        assertThat(pending.databaseId).isEqualTo(pendingCommandId)
        assertThat(pending.folderId).isEqualTo(inboxId)
        assertThat(pending.uids).isEqualTo(listOf(uid))
        assertThat(pending.flag).isEqualTo(Flag.SEEN)
    }

    @Test
    fun `write leaves the account number to the account manager`() = runTest {
        // Arrange
        val accountManager = get<LegacyAccountManager>() as CachingAccountManager
        val testSubject = get<AccountSettingsWriter>()
        val account = createValidatedAccount(AccountIdFactory.create())

        // Act
        testSubject.write(account)

        // Assert
        assertThat(accountManager.updatedAccounts).first()
            .prop(LegacyAccount::accountNumber).isEqualTo(UNASSIGNED_ACCOUNT_NUMBER)
    }

    @Test
    fun `failed folder settings commit does not save an account`() = runTest {
        // Arrange
        val accountManager = get<LegacyAccountManager>()
        assertThat(accountManager.findAll()).isEmpty()
        val accountId = AccountIdFactory.of(UUID.randomUUID().toString())
        val testSubject = AccountSettingsWriter(
            accountManager = accountManager,
            importedAccountPublisher = publisherFor(accountManager, FailingCommitStorageProvider(get())),
            localFoldersCreator = get(),
            clock = get(),
            avatarImageRepository = get(),
            context = get(),
        )
        val account = createValidatedAccount(accountId).copy(
            folders = listOf(ValidatedSettings.Folder("INBOX", emptyMap())),
        )

        // Act
        assertFailure { testSubject.write(account) }.isInstanceOf<IllegalStateException>()

        // Assert
        assertThat(accountManager.findAll()).isEmpty()
        assertThat(accountManager.findById(accountId)).isNull()
        assertThat(get<StorageProvider>().storage.getStringOrNull("accountUuids")).isNull()
    }

    @Test
    fun `successful import retains its avatar without sweeping account images`() = runTest {
        val manager = get<LegacyAccountManager>()
        val images = RecordingImportedAvatarRepository()
        val id = AccountIdFactory.create()

        avatarWriter(manager, images).write(imageAccount(id))

        assertThat(images.managedUris.contains(images.stagedUri)).isEqualTo(true)
        assertThat(images.cleanupCount).isEqualTo(0)
        assertThat(images.discarded).isEmpty()
        assertThat(images.temporarySource?.exists()).isEqualTo(false)
    }

    @Test
    fun `failed imported folder commit discards only unpublished avatar`() = runTest {
        val manager = get<LegacyAccountManager>()
        val images = RecordingImportedAvatarRepository()
        val id = AccountIdFactory.create()
        val account = imageAccount(id).copy(
            folders = listOf(ValidatedSettings.Folder("INBOX", emptyMap())),
        )

        assertFailure {
            avatarWriter(manager, images, FailingCommitStorageProvider(get())).write(account)
        }.isInstanceOf<IllegalStateException>()

        assertThat(manager.findById(id)).isNull()
        assertThat(images.discarded).isEqualTo(listOf(images.stagedUri))
        assertThat(images.cleanupCount).isEqualTo(0)
        assertThat(images.temporarySource?.exists()).isEqualTo(false)
    }

    @Test
    fun `ambiguous imported commit retains published image through canonical URI alias`() = runTest {
        val persisted = get<LegacyAccountManager>()
        val manager = object : LegacyAccountManager by persisted {
            override suspend fun create(account: LegacyAccount) {
                val avatar = account.profile.avatar
                val aliased = avatar.copy(
                    avatarImageUri = avatar.avatarImageUri?.replace("/account_avatars/", "/account_avatars/./"),
                )
                persisted.create(account.copy(profile = account.profile.copy(avatar = aliased)))
                throw IOException("Commit acknowledgement failed")
            }
        }
        val images = RecordingImportedAvatarRepository()
        val id = AccountIdFactory.create()

        assertFailure { avatarWriter(manager, images).write(imageAccount(id)) }.isInstanceOf<IOException>()

        assertThat(persisted.findById(id)?.profile?.avatar?.avatarImageUri)
            .isEqualTo(images.stagedUri.toString().replace("/account_avatars/", "/account_avatars/./"))
        assertThat(images.discarded).isEmpty()
        assertThat(images.cleanupCount).isEqualTo(0)
    }

    @Test
    fun `cancelled imported account creation discards unpublished avatar and rethrows cancellation`() = runTest {
        val persisted = get<LegacyAccountManager>()
        val manager = object : LegacyAccountManager by persisted {
            override suspend fun create(account: LegacyAccount) {
                throw CancellationException("Import cancelled")
            }
        }
        val images = RecordingImportedAvatarRepository()
        val id = AccountIdFactory.create()

        assertFailure {
            avatarWriter(manager, images).write(imageAccount(id))
        }.isInstanceOf<CancellationException>()

        assertThat(persisted.findById(id)).isNull()
        assertThat(images.discarded).isEqualTo(listOf(images.stagedUri))
    }

    @Test
    fun `successful import cannot remove a concurrently staged or published replacement`() = runTest {
        val persisted = get<LegacyAccountManager>()
        val images = RecordingImportedAvatarRepository()
        val id = AccountIdFactory.create()
        lateinit var replacementUri: KmpUri
        val manager = object : LegacyAccountManager by persisted {
            override suspend fun create(account: LegacyAccount) {
                persisted.create(account)
                // Another editor stages B as soon as the new account becomes observable.
                replacementUri = images.stageReplacement(account.id)
            }
        }
        fun publishReplacement() {
            persisted.updateSync(id) { account ->
                val avatar = account.profile.avatar.copy(avatarImageUri = replacementUri.toString())
                account.copy(profile = account.profile.copy(avatar = avatar))
            }
        }
        // If a sweep is reintroduced, publish B after it captures A, before its enumeration.
        images.beforeCleanup = { _, _ -> publishReplacement() }

        avatarWriter(manager, images).write(imageAccount(id))
        publishReplacement()

        assertThat(persisted.findById(id)?.profile?.avatar?.avatarImageUri).isEqualTo(replacementUri.toString())
        assertThat(images.managedUris.contains(replacementUri)).isEqualTo(true)
        assertThat(images.cleanupCount).isEqualTo(0)
        assertThat(images.discarded).isEmpty()
    }

    @Test
    fun `unsupported existing database bytes are preserved and account preferences remain unpublished`() = runTest {
        val manager = get<LegacyAccountManager>()
        val id = AccountIdFactory.create()
        val account = createValidatedAccount(id).copy(
            folders = listOf(ValidatedSettings.Folder("INBOX", mapOf("syncEnabled" to true))),
        )
        val files = get<StorageFilesProviderFactory>().createStorageFilesProvider(id)
        val databaseFile = files.getDatabaseFile()
        check(databaseFile.parentFile?.isDirectory == true || databaseFile.parentFile?.mkdirs() == true)
        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
            database.execSQL("CREATE TABLE sentinel (value TEXT)")
            database.execSQL("INSERT INTO sentinel VALUES ('preserved')")
            database.version = 93
        }
        val originalBytes = databaseFile.readBytes()
        var publications = 0
        val writer = avatarWriter(
            manager,
            RecordingImportedAvatarRepository(),
            publisher = ImportedAccountPublisher { _, _ -> publications++ },
            localFoldersCreator = realLocalFoldersCreator(manager),
        )

        assertFailure { writer.write(account) }.isInstanceOf<SQLiteException>()

        assertThat(databaseFile.readBytes().contentEquals(originalBytes)).isEqualTo(true)
        assertThat(publications).isEqualTo(0)
        assertThat(manager.findAll()).isEmpty()
        assertThat(get<StorageProvider>().storage.getAll().keys.any { it.startsWith("$id.") }).isEqualTo(false)
        assertThat(get<LocalStoreProvider>().existingInstance(id)).isNull()
    }

    @Test
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `retry after failed publication reuses the intended POP account and local role folders`() = runTest {
        val manager = get<LegacyAccountManager>()
        val id = AccountIdFactory.create()
        val validated = createValidatedAccount(id)
        val account = validated.copy(incoming = validated.incoming.copy(type = "pop3"))
        val attempts = mutableListOf<LegacyAccount>()
        val publisher = publisherFor(manager, get())
        val writer = avatarWriter(
            manager,
            RecordingImportedAvatarRepository(),
            publisher = ImportedAccountPublisher { prepared, pending ->
                attempts += prepared
                if (attempts.size == 1) error("Synthetic publication failure")
                publisher.publishImportedAccount(prepared, pending)
            },
            localFoldersCreator = realLocalFoldersCreator(manager),
        )

        assertFailure { writer.write(account) }.isInstanceOf<IllegalStateException>()
        assertThat(manager.findAll()).isEmpty()
        assertThat(get<LocalStoreProvider>().existingInstance(id)).isNull()

        val result = writer.write(account)

        fun roles(saved: LegacyAccount) = listOf(saved.draftsFolderId, saved.sentFolderId, saved.trashFolderId)
        assertThat(result.second.uuid).isEqualTo(id.toString())
        assertThat(attempts.map { it.id }).isEqualTo(listOf(id, id))
        assertThat(roles(attempts[0]).all { it != null && it > 0 }).isEqualTo(true)
        assertThat(roles(attempts[1])).isEqualTo(roles(attempts[0]))
        assertThat(manager.findAll().map { it.id }).isEqualTo(listOf(id))
        val store = get<LocalStoreProvider>().getInstance(id)
        val folderCount = store.database.execute(false) { database ->
            database.rawQuery("SELECT COUNT(*) FROM folders WHERE local_only = 1", null).use {
                check(it.moveToFirst())
                it.getInt(0)
            }
        }
        assertThat(folderCount).isEqualTo(4)
    }

    @Test
    fun `mail service activation failure retains the published import result and preferences`() = runTest {
        val manager = get<LegacyAccountManager>()
        val id = AccountIdFactory.create()
        val account = createValidatedAccount(id).copy(
            folders = listOf(ValidatedSettings.Folder("INBOX", mapOf("syncEnabled" to true))),
        )
        val writer = avatarWriter(
            manager,
            RecordingImportedAvatarRepository(),
            activateServices = { error("Synthetic activation failure") },
        )

        val result = writer.write(account)

        assertThat(result.second.uuid).isEqualTo(id.toString())
        assertThat(manager.findAll().map { it.id }).isEqualTo(listOf(id))
        assertThat(get<StorageProvider>().storage.getStringOrNull("$id.INBOX.syncEnabled")).isEqualTo("true")
    }

    private fun imageAccount(id: AccountId): ValidatedSettings.Account {
        val account = createValidatedAccount(id)
        return account.copy(
            settings = account.settings + ("avatarType" to AvatarTypeDto.IMAGE),
            avatarImage = "aW1hZ2UgYnl0ZXM=",
        )
    }

    private fun avatarWriter(
        manager: LegacyAccountManager,
        images: AvatarImageRepository,
        storage: StorageProvider = get(),
        publisher: ImportedAccountPublisher = publisherFor(manager, storage),
        localFoldersCreator: SpecialLocalFoldersCreator = get(),
        activateServices: () -> Unit = {},
    ) = AccountSettingsWriter(
        accountManager = manager,
        importedAccountPublisher = publisher,
        localFoldersCreator = localFoldersCreator,
        clock = get(),
        avatarImageRepository = images,
        context = get(),
        activateServices = activateServices,
    )

    private fun publisherFor(manager: LegacyAccountManager, storage: StorageProvider) =
        ImportedAccountPublisher { account, pending ->
            // The production data source commits both sets of values in one editor.
            val editor = storage.createStorageEditor()
            pending.forEach { (key, value) -> editor.putString(key, value) }
            check(editor.commit()) { "Synthetic publication failure" }
            manager.create(account)
        }

    private fun realLocalFoldersCreator(manager: LegacyAccountManager) =
        SpecialLocalFoldersCreator(manager, get<LocalStoreProvider>(), get())

    private fun createValidatedAccount(accountId: AccountId): ValidatedSettings.Account {
        val serverSettings = mapOf<String, Any?>(
            "host" to "example.com",
            "port" to 993,
            "connectionSecurity" to "SSL_TLS_REQUIRED",
            "authenticationType" to "PLAIN",
            "username" to "user",
            "password" to null,
            "clientCertificateAlias" to null,
        )
        return ValidatedSettings.Account(
            uuid = accountId.toString(),
            name = "Imported",
            incoming = ValidatedSettings.Server("imap", serverSettings, emptyMap()),
            outgoing = ValidatedSettings.Server("smtp", serverSettings, emptyMap()),
            settings = AccountSettingsDescriptions.validate(Settings.VERSION, emptyMap(), true),
            identities = listOf(
                ValidatedSettings.Identity(
                    name = "Sender",
                    email = "user@example.com",
                    description = null,
                    settings = IdentitySettingsDescriptions.validate(Settings.VERSION, emptyMap(), true),
                ),
            ),
            folders = emptyList(),
        )
    }
}

/** Reads from [delegate], but every commit fails without writing anything. */
private class FailingCommitStorageProvider(private val delegate: StorageProvider) : StorageProvider {
    override val storage: Storage get() = delegate.storage

    override fun createStorageEditor(): StorageEditor = FailingCommitStorageEditor()
}

private class FailingCommitStorageEditor : StorageEditor {
    override fun putBoolean(key: String, value: Boolean): StorageEditor = this
    override fun putInt(key: String, value: Int): StorageEditor = this
    override fun putLong(key: String, value: Long): StorageEditor = this
    override fun putString(key: String, value: String?): StorageEditor = this
    override fun remove(key: String): StorageEditor = this
    override fun commit(): Boolean = false
}

private class CachingAccountManager(private val storageManager: LegacyAccountManager) : LegacyAccountManager {
    private val accounts = MutableStateFlow(storageManager.findAll())

    val updatedAccounts = mutableListOf<LegacyAccount>()

    override fun findAll(): List<LegacyAccount> = accounts.value

    override fun observeAll(): Flow<List<LegacyAccount>> = accounts

    override fun findById(accountId: AccountId): LegacyAccount? = findAll().firstOrNull { it.id == accountId }

    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> =
        accounts.map { list -> list.firstOrNull { it.id == accountId } }

    override fun moveAccount(accountId: AccountId, newPosition: Int) = error("Not supported")

    override suspend fun create(account: LegacyAccount) = createSync(account)

    override fun createSync(account: LegacyAccount) {
        updatedAccounts.add(account)
        storageManager.createSync(account)
        accounts.value = storageManager.findAll()
    }

    override suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        updateSync(accountId, transform)

    override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        findById(accountId)?.let(transform)?.also { createSync(it) }
}

private class RecordingImportedAvatarRepository : AvatarImageRepository {
    lateinit var stagedUri: KmpUri
    var temporarySource: File? = null
    var retainedUri: KmpUri? = null
    var cleanupCount = 0
    val managedUris = mutableSetOf<KmpUri>()
    val discarded = mutableListOf<KmpUri>()
    var beforeCleanup: ((AccountId, KmpUri?) -> Unit)? = null

    override suspend fun update(id: AccountId, imageUri: KmpUri): KmpUri {
        temporarySource = File(checkNotNull(imageUri.path))
        check(temporarySource?.isFile == true)
        val stagedFile = File(checkNotNull(temporarySource?.parentFile), "account_avatars/$id-00000000-0000-0000-0000-000000000001.jpg")
        stagedUri = stagedFile.toURI().toString().toKmpUri().buildUpon().appendQueryParameter("v", "1").build()
        managedUris += stagedUri
        return stagedUri
    }

    fun stageReplacement(id: AccountId): KmpUri {
        val file = File(
            checkNotNull(temporarySource?.parentFile),
            "account_avatars/$id-00000000-0000-0000-0000-000000000002.jpg",
        )
        return file.toURI().toString().toKmpUri().also { managedUris += it }
    }

    override suspend fun deleteUnused(id: AccountId, currentImageUri: KmpUri?) {
        beforeCleanup?.invoke(id, currentImageUri)
        cleanupCount++
        retainedUri = currentImageUri
        managedUris.removeAll { it.path != currentImageUri?.path }
    }

    override suspend fun discard(id: AccountId, imageUri: KmpUri) {
        discarded += imageUri
        managedUris.remove(imageUri)
    }

    override suspend fun delete(id: AccountId) = error("Import must not delete every avatar for an account")
}
