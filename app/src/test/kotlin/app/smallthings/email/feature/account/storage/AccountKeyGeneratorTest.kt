package app.smallthings.email.feature.account.storage

import app.smallthings.email.account.fake.FakeAccountAvatarData
import app.smallthings.email.account.fake.FakeAccountData
import app.smallthings.email.account.fake.FakeAccountProfileData
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.AccountPreferences
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.account.withConcreteClientIdentity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.fake.FakeStorage
import app.smallthings.email.feature.account.storage.fake.FakeStorageEditor
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Test
import net.thunderbird.components.core.logging.testing.TestLogger
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.verify

class AccountKeyGeneratorTest {

    @Test
    fun `create should combine account ID with key`() {
        // Arrange
        val accountId = FakeAccountData.ACCOUNT_ID
        val testSubject = AccountKeyGenerator(accountId)
        val key = "testKey"

        // Act
        val result = testSubject.create(key)

        // Assert
        assertThat(result).isEqualTo("$accountId.$key")
    }

    @Test
    fun `create should fail with empty key`() {
        // Arrange
        val accountId = FakeAccountData.ACCOUNT_ID
        val testSubject = AccountKeyGenerator(accountId)
        val key = ""

        // Act & Assert
        assertFailure {
            testSubject.create(key)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Key must not be empty")
    }

    @Test
    fun `create should work with different account IDs`() {
        // Arrange
        val accountId1 = FakeAccountData.ACCOUNT_ID
        val accountId2 = FakeAccountData.ACCOUNT_ID_OTHER
        val testSubject1 = AccountKeyGenerator(accountId1)
        val testSubject2 = AccountKeyGenerator(accountId2)
        val key = "testKey"

        // Act
        val result1 = testSubject1.create(key)
        val result2 = testSubject2.create(key)

        // Assert
        assertThat(result1).isEqualTo("$accountId1.$key")
        assertThat(result2).isEqualTo("$accountId2.$key")
        assertThat(result1).isNotEqualTo(result2)
    }
}

class AccountStorageLegacyModuleKtTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        featureAccountStorageLegacyModule.verify()
    }
}

class LegacyAccountStorageHandlerTest {
    @Test
    fun `native account adapter preserves legacy enums and distinct creation defaults`() {
        with(AccountPreferences) {
            assertThat(sort).isEqualTo(SortType.SORT_DATE)
            assertThat(quote).isEqualTo(QuoteStyle.PREFIX)
            assertThat(pictures).isEqualTo(ShowPictures.NEVER)
            assertThat(expunge).isEqualTo(Expunge.EXPUNGE_IMMEDIATELY)
            assertThat(selection).isEqualTo(SpecialFolderSelection.AUTOMATIC)
            assertThat(light).isEqualTo(NotificationLight.Disabled)
            assertThat(mode("folderNotifyNewMailMode")).isEqualTo(FolderMode.ALL)
            assertThat(mode("folderDisplayMode")).isEqualTo(FolderMode.NOT_SECOND_CLASS)
            assertThat(mode("folderSyncMode")).isEqualTo(FolderMode.FIRST_CLASS)
            assertThat(mode("folderPushMode")).isEqualTo(FolderMode.NONE)
            assertThat(flag("notifyOnCreation")).isTrue()
            assertThat(flag("notifyNewMail")).isFalse()
            assertThat(flag("notifySelfNewMail")).isTrue()
            assertThat(number("automaticCheckIntervalMinutes")).isEqualTo(AccountDefaultsProvider.DEFAULT_SYNC_INTERVAL)
            assertThat(ringtone).isEqualTo(AccountDefaultsProvider.DEFAULT_RINGTONE_URI)
        }
    }

    private val serverSettingsDtoSerializer = ServerSettingsDtoSerializer()
    private val avatarDtoStorageHandler = LegacyAvatarDtoStorageHandler()
    private val profileDtoStorageHandler = LegacyProfileDtoStorageHandler(avatarDtoStorageHandler)
    private val logger = TestLogger()

    private val testSubject = LegacyAccountStorageHandler(
        serverSettingsDtoSerializer = serverSettingsDtoSerializer,
        profileDtoStorageHandler = profileDtoStorageHandler,
        logger = logger,
    )

    @Test
    fun `initializer writes only missing privacy keys and materialized inherited profile`() {
        val storage = createStorageWithAccount(ACCOUNT_ID, mapOf(
            "hideUserAgent" to "true", "hideTimeZone" to "true",
            "client_id_preset_key" to "thunderbird_desktop",
            "$ACCOUNT_ID.hideUserAgent" to "false",
            "$ACCOUNT_ID.oAuthState" to "opaque-state",
        ))
        val editor = FakeStorageEditor()
        assertThat(testSubject.needsPrivacyInitialization(ACCOUNT_ID, storage)).isTrue()
        assertThat(testSubject.initializePrivacySettings(ACCOUNT_ID, storage, editor)).isTrue()
        assertThat(editor.values.keys).isEqualTo(setOf(
            "$ACCOUNT_ID.hideTimeZone", "$ACCOUNT_ID.incomingServerSettings",
        ))
        assertThat(editor.values["$ACCOUNT_ID.hideTimeZone"]).isEqualTo("true")
        val incoming = serverSettingsDtoSerializer.deserialize(
            requireNotNull(editor.values["$ACCOUNT_ID.incomingServerSettings"]),
        )
        assertThat(incoming.extra["clientIdPresetKey"]).isEqualTo("thunderbird_desktop")

        val committed = FakeStorage(storage.getAll() + editor.values.mapValues { requireNotNull(it.value) })
        assertThat(testSubject.needsPrivacyInitialization(ACCOUNT_ID, committed)).isFalse()
        val repeated = FakeStorageEditor()
        assertThat(testSubject.initializePrivacySettings(ACCOUNT_ID, committed, repeated)).isFalse()
        assertThat(repeated.values).isEqualTo(emptyMap<String, String?>())
        assertThat(committed.getBoolean("$ACCOUNT_ID.hideUserAgent", true)).isFalse()
        assertThat(committed.getString("$ACCOUNT_ID.oAuthState")).isEqualTo("opaque-state")
    }

    @Test
    fun `load should populate email from first identity`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.name.0" to "John Doe",
                "$ACCOUNT_ID.email.0" to "john@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.email).isEqualTo("john@example.com")
        assertThat(result.senderName).isEqualTo("John Doe")
        assertThat(result.identities.size).isEqualTo(1)
        assertThat(result.identities.first().email).isEqualTo("john@example.com")
    }

    @Test
    fun `load should set name to null when profile description is empty`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.description" to "",
                "$ACCOUNT_ID.email.0" to "test@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.name).isNull()
    }

    @Test
    fun `load should set name when profile description is present`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.description" to "Work Account",
                "$ACCOUNT_ID.email.0" to "test@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.name).isEqualTo("Work Account")
    }

    @Test
    fun `load should set openPgpProvider to null when not stored`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.email.0" to "test@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.openPgpProvider).isNull()
        assertThat(result.isOpenPgpProviderConfigured()).isFalse()
    }

    @Test
    fun `load should set openPgpProvider to null when stored value is empty`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.openPgpProvider" to "",
                "$ACCOUNT_ID.email.0" to "test@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.openPgpProvider).isNull()
        assertThat(result.isOpenPgpProviderConfigured()).isFalse()
    }

    @Test
    fun `load should set openPgpProvider when stored value is present`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.openPgpProvider" to "org.sufficientlysecure.keychain",
                "$ACCOUNT_ID.email.0" to "test@example.com",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.openPgpProvider).isEqualTo("org.sufficientlysecure.keychain")
        assertThat(result.isOpenPgpProviderConfigured()).isTrue()
    }

    @Test
    fun `old account preferences do not change the fixed behavior`() {
        val storage = createStorageWithAccount(ACCOUNT_ID, mapOf(
            "$ACCOUNT_ID.displayCount" to "25",
            "$ACCOUNT_ID.maximumPolledMessageAge" to "7",
            "$ACCOUNT_ID.maximumAutoDownloadMessageSize" to "4096",
            "$ACCOUNT_ID.idleRefreshMinutes" to "6",
            "$ACCOUNT_ID.deletePolicy" to "0",
            "$ACCOUNT_ID.markMessageAsReadOnDelete" to "false",
            "$ACCOUNT_ID.messageFormat" to "AUTO",
            "$ACCOUNT_ID.quoteStyle" to "HEADER",
            "$ACCOUNT_ID.quotePrefix" to "| ",
            "$ACCOUNT_ID.stripSignature" to "false",
            "$ACCOUNT_ID.defaultQuotedTextShown" to "false",
            "$ACCOUNT_ID.replyAfterQuote" to "true",
            "$ACCOUNT_ID.messageReadReceipt" to "true",
            "$ACCOUNT_ID.alwaysShowCcBcc" to "true",
            "$ACCOUNT_ID.notifyMailCheck" to "true",
            "$ACCOUNT_ID.ignoreChatMessages" to "true",
            "$ACCOUNT_ID.notifyContactsMailOnly" to "true",
            "$ACCOUNT_ID.syncRemoteDeletions" to "false",
            "$ACCOUNT_ID.uploadSentMessages" to "false",
            "$ACCOUNT_ID.automaticCheckIntervalMinutes" to "30",
        ))
        val result = testSubject.load(ACCOUNT_ID, storage)

        assertThat(result.maximumAutoDownloadMessageSize).isEqualTo(131_072)
        assertThat(result.idleRefreshMinutes).isEqualTo(24)
        assertThat(result.deletePolicy).isEqualTo(DeletePolicy.ON_DELETE)
        assertThat(result.isMarkMessageAsReadOnDelete).isTrue()
        assertThat(result.messageFormat).isEqualTo(MessageFormat.HTML)
        assertThat(result.isMessageFormatAuto).isFalse()
        assertThat(result.quoteStyle).isEqualTo(QuoteStyle.HEADER)
        assertThat(result.isNotifySync).isFalse()
        assertThat(result.isSyncRemoteDeletions).isFalse()
        assertThat(result.isUploadSentMessages).isFalse()
        assertThat(result.automaticCheckIntervalMinutes).isEqualTo(30)

        val editor = FakeStorageEditor()
        testSubject.save(result, storage, editor)
        assertThat(storage.getString("$ACCOUNT_ID.maximumPolledMessageAge")).isEqualTo("7")
        assertThat(editor.values["$ACCOUNT_ID.maximumPolledMessageAge"]).isEqualTo("-1")
        assertThat(storage.getString("$ACCOUNT_ID.displayCount")).isEqualTo("25")
        assertThat(editor.values["$ACCOUNT_ID.displayCount"]).isEqualTo("0")
        assertThat(storage.getString("$ACCOUNT_ID.alwaysShowCcBcc")).isEqualTo("true")
        assertThat(editor.values["$ACCOUNT_ID.alwaysShowCcBcc"]).isEqualTo("false")
        assertThat(editor.values["$ACCOUNT_ID.quotePrefix"]).isEqualTo(">")
        assertThat(editor.values["$ACCOUNT_ID.defaultQuotedTextShown"]).isEqualTo("true")
        assertThat(editor.values["$ACCOUNT_ID.replyAfterQuote"]).isEqualTo("false")
        assertThat(editor.values["$ACCOUNT_ID.stripSignature"]).isEqualTo("true")
        for (key in listOf("ignoreChatMessages", "notifyContactsMailOnly")) {
            assertThat(storage.getString("$ACCOUNT_ID.$key")).isEqualTo("true")
            assertThat(editor.values["$ACCOUNT_ID.$key"]).isEqualTo("false")
        }
        assertThat(storage.getString("$ACCOUNT_ID.messageReadReceipt")).isEqualTo("true")
        assertThat(editor.values["$ACCOUNT_ID.messageReadReceipt"]).isEqualTo("false")
        assertThat(editor.values["$ACCOUNT_ID.syncRemoteDeletions"]).isEqualTo("false")
    }

    @Test
    fun `opening messages stays read-enabled when loading or saving the legacy false setting`() {
        val key = "$ACCOUNT_ID.markMessageAsReadOnView"
        val storage = createStorageWithAccount(ACCOUNT_ID, mapOf(key to "false"))
        val account = testSubject.load(ACCOUNT_ID, storage)
        val editor = FakeStorageEditor()

        testSubject.save(account, storage, editor)

        assertThat(storage.getString(key)).isEqualTo("false")
        assertThat(editor.values[key]).isEqualTo("true")
    }

    @Test
    fun `load should preserve sort directions for all sort types`() {
        // Arrange
        val storage = createStorageWithAccount(
            accountId = ACCOUNT_ID,
            additionalValues = mapOf(
                "$ACCOUNT_ID.sortTypeEnum" to SortType.SORT_SUBJECT.name,
                "$ACCOUNT_ID.sortAscending" to "false",
                "$ACCOUNT_ID.sortAscending.${SortType.SORT_DATE.name}" to "true",
            ),
        )

        // Act
        val result = testSubject.load(ACCOUNT_ID, storage)

        // Assert
        assertThat(result.sortAscending[SortType.SORT_SUBJECT]).isEqualTo(false)
        assertThat(result.sortAscending[SortType.SORT_DATE]).isEqualTo(true)
    }

    @Test
    fun `save should persist sort directions for all sort types`() {
        // Arrange
        val account = createTestAccount(ACCOUNT_ID).copy(
            sortType = SortType.SORT_SUBJECT,
            sortAscending = mapOf(SortType.SORT_SUBJECT to false, SortType.SORT_DATE to true),
        )
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.save(account, storage, editor)

        // Assert
        assertThat(editor.values["$ACCOUNT_ID.sortAscending"]).isEqualTo("false")
        assertThat(editor.values["$ACCOUNT_ID.sortAscending.${SortType.SORT_DATE.name}"]).isEqualTo("true")
    }

    @Test
    fun `save should persist account settings and identities`() {
        // Arrange
        val account = createTestAccount(ACCOUNT_ID)
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.save(account, storage, editor)

        // Assert
        assertThat(editor.values["accountUuids"]).isEqualTo(ACCOUNT_ID.toString())
        assertThat(editor.values["$ACCOUNT_ID.name.0"]).isEqualTo("Test User")
        assertThat(editor.values["$ACCOUNT_ID.email.0"]).isEqualTo("user@example.com")
        assertThat(editor.values["$ACCOUNT_ID.description"]).isEqualTo("Test Account")
    }

    @Test
    fun `saving a legacy account preserves its configurable fields`() {
        // Arrange
        val account = createAccountWithNonDefaultValues(ACCOUNT_ID)

        // Act
        val result = saveAndLoad(account)

        // Assert
        assertThat(result).isEqualTo(FixedAccountSettings.applyTo(account))
    }

    @Test
    fun `load should return null for saved null values`() {
        // Arrange
        val account = createAccountWithNonDefaultValues(ACCOUNT_ID).copy(
            oAuthState = null,
            alwaysBcc = null,
            legacyInboxFolder = null,
            importedDraftsFolder = null,
            importedSentFolder = null,
            importedTrashFolder = null,
            importedArchiveFolder = null,
            importedSpamFolder = null,
            importedAutoExpandFolder = null,
            inboxFolderId = null,
            draftsFolderId = null,
            sentFolderId = null,
            trashFolderId = null,
            archiveFolderId = null,
            spamFolderId = null,
            autoExpandFolderId = null,
            openPgpProvider = null,
        )

        // Act
        val result = saveAndLoad(account)

        // Assert
        assertThat(result).isEqualTo(FixedAccountSettings.applyTo(account))
    }

    @Test
    fun `load should return the default for a saved null ringtone`() {
        // Arrange
        val account = createAccountWithNonDefaultValues(ACCOUNT_ID).copy(
            notificationSettings = NotificationSettings(isRingEnabled = true, ringtone = null),
        )

        // Act
        val result = saveAndLoad(account)

        // Assert
        assertThat(result.notificationSettings.ringtone).isEqualTo(AccountDefaultsProvider.DEFAULT_RINGTONE_URI)
    }

    @Test
    fun `delete should remove account keys without affecting other accounts`() {
        // Arrange
        val otherAccountId = "other_account_id"
        val initialValues = mapOf(
            "accountUuids" to "$ACCOUNT_ID,$otherAccountId",
            "$ACCOUNT_ID.email" to "test@example.com",
            "$ACCOUNT_ID.description" to "Test Account",
            "$ACCOUNT_ID.cryptoApp" to "legacy_crypto_app",
            "$ACCOUNT_ID.folder.1.displayMode" to "FIRST_CLASS",
            "$ACCOUNT_ID.identity.email.0" to "identity@example.com",
            "$otherAccountId.email" to "other@example.com",
        )
        val storage = FakeStorage(initialValues)
        val editor = FakeStorageEditor()

        // Act
        testSubject.delete(ACCOUNT_ID, storage, editor)

        // Assert
        assertThat(editor.removedKeys).contains("$ACCOUNT_ID.email")
        assertThat(editor.removedKeys).contains("$ACCOUNT_ID.description")
        assertThat(editor.removedKeys).contains("$ACCOUNT_ID.cryptoApp")
        assertThat(editor.removedKeys).contains("$ACCOUNT_ID.folder.1.displayMode")
        assertThat(editor.removedKeys).contains("$ACCOUNT_ID.identity.email.0")
        assertThat(editor.removedKeys.all { it.startsWith("$ACCOUNT_ID.") }).isEqualTo(true)
        val remainingValues = (initialValues - editor.removedKeys.toSet()) + editor.values
            .filterValues { it != null }
            .mapValues { (_, value) -> requireNotNull(value) }
        assertThat(remainingValues).isEqualTo(
            mapOf(
                "accountUuids" to otherAccountId,
                "$otherAccountId.email" to "other@example.com",
            ),
        )
    }

    /**
     * Saves [account] the way the real storage does (a null string removes the key) and loads it again.
     */
    private fun saveAndLoad(account: LegacyAccount): LegacyAccount {
        val editor = FakeStorageEditor()
        testSubject.save(account, FakeStorage(), editor)
        val storedValues = editor.values.filterValues { it != null }.mapValues { (_, value) -> requireNotNull(value) }

        return testSubject.load(account.id, FakeStorage(storedValues))
    }

    @Suppress("LongMethod")
    private fun createAccountWithNonDefaultValues(accountId: AccountId): LegacyAccount {
        val identities = listOf(
            Identity(
                name = "Test User",
                email = "user@example.com",
                signatureUse = true,
                signature = "-- Test",
                signatureIsHtml = true,
                description = "Main identity",
                replyTo = "reply@example.com",
            ),
            Identity(
                name = "Alias",
                email = "alias@example.com",
                description = "Alias identity",
            ),
        )
        return LegacyAccount(
            id = accountId,
            name = "Test Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Test Account",
                color = 0xFF0000,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "TA",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            deletePolicy = DeletePolicy.ON_DELETE,
            incomingServerSettings = DEFAULT_SERVER_SETTINGS.withConcreteClientIdentity(),
            outgoingServerSettings = DEFAULT_SERVER_SETTINGS.copy(type = "smtp", port = 465),
            oAuthState = "oauth-state",
            alwaysBcc = "bcc@example.com",
            automaticCheckIntervalMinutes = 30,
            isNotifyNewMail = true,
            folderNotifyNewMailMode = FolderMode.FIRST_CLASS,
            isNotifySelfNewMail = false,
            legacyInboxFolder = "INBOX",
            importedDraftsFolder = "Drafts",
            importedSentFolder = "Sent",
            importedTrashFolder = "Trash",
            importedArchiveFolder = "Archive",
            importedSpamFolder = "Spam",
            inboxFolderId = 1,
            draftsFolderId = 2,
            sentFolderId = 3,
            trashFolderId = 4,
            archiveFolderId = 5,
            spamFolderId = 6,
            draftsFolderSelection = SpecialFolderSelection.MANUAL,
            sentFolderSelection = SpecialFolderSelection.MANUAL,
            trashFolderSelection = SpecialFolderSelection.MANUAL,
            archiveFolderSelection = SpecialFolderSelection.MANUAL,
            spamFolderSelection = SpecialFolderSelection.MANUAL,
            importedAutoExpandFolder = "Expand",
            autoExpandFolderId = 7,
            folderDisplayMode = FolderMode.ALL,
            folderSyncMode = FolderMode.ALL,
            folderPushMode = FolderMode.FIRST_CLASS,
            accountNumber = 3,
            isNotifySync = true,
            sortType = SortType.SORT_SUBJECT,
            sortAscending = mapOf(SortType.SORT_SUBJECT to false, SortType.SORT_DATE to true),
            showPictures = ShowPictures.ALWAYS,
            isSignatureBeforeQuotedText = true,
            expungePolicy = Expunge.EXPUNGE_MANUALLY,
            maxPushFolders = 5,
            idleRefreshMinutes = 12,
            useCompression = false,
            isSendClientInfoEnabled = false,
            isHideUserAgent = true,
            isHideTimeZone = true,
            isSubscribedFoldersOnly = true,
            maximumAutoDownloadMessageSize = 65536,
            messageFormat = MessageFormat.AUTO,
            isMessageFormatAuto = true,
            quoteStyle = QuoteStyle.HEADER,
            isSyncRemoteDeletions = false,
            openPgpProvider = "org.sufficientlysecure.keychain",
            openPgpKey = 42,
            autocryptPreferEncryptMutual = true,
            isOpenPgpHideSignOnly = false,
            isOpenPgpEncryptSubject = false,
            isOpenPgpEncryptAllDrafts = false,
            isMarkMessageAsReadOnDelete = false,
            isRemoteSearchFullText = true,
            remoteSearchNumResults = 50,
            isUploadSentMessages = false,
            lastSyncTime = 1_700_000_000_000,
            lastFolderListRefreshTime = 1_700_000_001_000,
            isFinishedSetup = false,
            messagesNotificationChannelVersion = 4,
            identities = identities,
            notificationSettings = NotificationSettings(
                isRingEnabled = false,
                ringtone = "content://ringtone",
                light = NotificationLight.Blue,
                vibration = NotificationVibration(isEnabled = true, pattern = VibratePattern.Pattern3, repeatCount = 2),
            ),
            shouldMigrateToOAuth = true,
            folderPathDelimiter = ".",
        )
    }

    private fun createStorageWithAccount(
        accountId: AccountId,
        additionalValues: Map<String, String> = emptyMap(),
    ): FakeStorage {
        val serverSettingsJson = serverSettingsDtoSerializer.serialize(DEFAULT_SERVER_SETTINGS)
        val baseValues = mapOf(
            "$accountId.incomingServerSettings" to serverSettingsJson,
            "$accountId.outgoingServerSettings" to serverSettingsJson,
        )
        return FakeStorage(baseValues + additionalValues)
    }

    private fun createTestAccount(accountId: AccountId): LegacyAccount {
        return LegacyAccount(
            id = accountId,
            name = "Test Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Test Account",
                color = 0,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "T",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            incomingServerSettings = DEFAULT_SERVER_SETTINGS.withConcreteClientIdentity(),
            outgoingServerSettings = DEFAULT_SERVER_SETTINGS,
            identities = listOf(
                Identity(
                    name = "Test User",
                    email = "user@example.com",
                ),
            ),
        )
    }

    private companion object {
        val ACCOUNT_ID = FakeAccountData.ACCOUNT_ID

        val DEFAULT_SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user@example.com",
            password = "password",
            clientCertificateAlias = null,
        )
    }
}

class LegacyAvatarDtoStorageHandlerTest {
    private val testSubject = LegacyAvatarDtoStorageHandler()

    @Test
    fun `load should populate avatar data from storage`() {
        // Arrange
        val storage = createStorage(accountId)

        // Act
        val result = testSubject.load(accountId, storage)

        // Assert
        assertThat(result.accountId).isEqualTo(accountId)
        assertThat(result.avatarType).isEqualTo(AVATAR_TYPE)
        assertThat(result.avatarMonogram).isEqualTo(AVATAR_MONOGRAM)
        assertThat(result.avatarImageUri).isEqualTo(AVATAR_IMAGE_URI)
        assertThat(result.avatarIconName).isEqualTo(AVATAR_ICON_NAME)
    }

    @Test
    fun `save should store avatar data to storage`() {
        // Arrange
        val avatarDto = createAvatarDto(accountId)
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.save(avatarDto, storage, editor)

        // Assert
        assertThat(editor.values["$accountId.avatarType"]).isEqualTo(AVATAR_TYPE.name)
        assertThat(editor.values["$accountId.avatarMonogram"]).isEqualTo(AVATAR_MONOGRAM)
        assertThat(editor.values["$accountId.avatarImageUri"]).isEqualTo(AVATAR_IMAGE_URI)
        assertThat(editor.values["$accountId.avatarIconName"]).isEqualTo(null)
    }

    @Test
    fun `delete should remove avatar data from storage`() {
        // Arrange
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.delete(accountId, storage, editor)

        // Assert
        assertThat(editor.removedKeys).contains("$accountId.avatarType")
        assertThat(editor.removedKeys).contains("$accountId.avatarMonogram")
        assertThat(editor.removedKeys).contains("$accountId.avatarImageUri")
        assertThat(editor.removedKeys).contains("$accountId.avatarIconName")
    }

    private fun createAvatarDto(accountId: AccountId): AvatarDto {
        return AvatarDto(
            accountId = accountId,
            avatarType = AVATAR_TYPE,
            avatarMonogram = AVATAR_MONOGRAM,
            avatarImageUri = AVATAR_IMAGE_URI,
            avatarIconName = null,
        )
    }

    private fun createStorage(accountId: AccountId): FakeStorage {
        return FakeStorage(
            mapOf(
                "$accountId.avatarType" to AVATAR_TYPE.name,
                "$accountId.avatarMonogram" to AVATAR_MONOGRAM,
                "$accountId.avatarImageUri" to AVATAR_IMAGE_URI,
                "$accountId.avatarIconName" to AVATAR_ICON_NAME,
            ),
        )
    }

    private companion object {
        val accountId = FakeAccountData.ACCOUNT_ID

        val AVATAR_TYPE = AvatarTypeDto.MONOGRAM
        const val AVATAR_MONOGRAM = "TB"
        const val AVATAR_IMAGE_URI = FakeAccountAvatarData.AVATAR_IMAGE_URI
        const val AVATAR_ICON_NAME = "icon-name"
    }
}

class LegacyProfileDtoStorageHandlerTest {
    private val avatarDtoStorageHandler = LegacyAvatarDtoStorageHandler()
    private val testSubject = LegacyProfileDtoStorageHandler(avatarDtoStorageHandler)

    @Test
    fun `load should populate profile data from storage`() {
        // Arrange
        val storage = createStorage(accountId)

        // Act
        val result = testSubject.load(accountId, storage)

        // Assert
        assertThat(result.id).isEqualTo(accountId)
        assertThat(result.name).isEqualTo(NAME)
        assertThat(result.color).isEqualTo(COLOR)
        assertThat(result.avatar.avatarType).isEqualTo(AvatarTypeDto.IMAGE)
        assertThat(result.avatar.avatarMonogram).isEqualTo(null)
        assertThat(result.avatar.avatarImageUri).isEqualTo(AVATAR_IMAGE_URI)
        assertThat(result.avatar.avatarIconName).isEqualTo(null)
    }

    @Test
    fun `save should store profile data to storage`() {
        // Arrange
        val profileDto = createProfileDto(accountId)
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.save(profileDto, storage, editor)

        // Assert
        assertThat(editor.values["$accountId.description"]).isEqualTo(NAME)
        assertThat(editor.values["$accountId.chipColor"]).isEqualTo(COLOR.toString())
        assertThat(editor.values["$accountId.avatarType"]).isEqualTo("IMAGE")
        assertThat(editor.values["$accountId.avatarMonogram"]).isEqualTo(null)
        assertThat(editor.values["$accountId.avatarImageUri"]).isEqualTo(AVATAR_IMAGE_URI)
        assertThat(editor.values["$accountId.avatarIconName"]).isEqualTo(null)
    }

    @Test
    fun `delete should remove profile data from storage`() {
        // Arrange
        val storage = FakeStorage()
        val editor = FakeStorageEditor()

        // Act
        testSubject.delete(accountId, storage, editor)

        // Assert
        assertThat(editor.removedKeys).contains("$accountId.description")
        assertThat(editor.removedKeys).contains("$accountId.chipColor")
        assertThat(editor.removedKeys).contains("$accountId.avatarType")
        assertThat(editor.removedKeys).contains("$accountId.avatarMonogram")
        assertThat(editor.removedKeys).contains("$accountId.avatarImageUri")
        assertThat(editor.removedKeys).contains("$accountId.avatarIconName")
    }

    private fun createProfileDto(accountId: AccountId): ProfileDto {
        return ProfileDto(
            id = accountId,
            name = NAME,
            color = COLOR,
            avatar = AvatarDto(
                accountId = accountId,
                avatarType = AvatarTypeDto.IMAGE,
                avatarMonogram = null,
                avatarImageUri = AVATAR_IMAGE_URI,
                avatarIconName = null,
            ),
        )
    }

    private fun createStorage(accountId: AccountId): FakeStorage {
        return FakeStorage(
            mapOf(
                "$accountId.description" to NAME,
                "$accountId.chipColor" to COLOR.toString(),
                "$accountId.avatarType" to AVATAR_TYPE.name,
                "$accountId.avatarImageUri" to AVATAR_IMAGE_URI,
            ),
        )
    }

    private companion object {
        val accountId = FakeAccountData.ACCOUNT_ID

        const val NAME = FakeAccountProfileData.PROFILE_NAME
        const val COLOR = FakeAccountProfileData.PROFILE_COLOR

        val AVATAR_TYPE = AvatarTypeDto.IMAGE
        const val AVATAR_IMAGE_URI = FakeAccountAvatarData.AVATAR_IMAGE_URI
    }
}
