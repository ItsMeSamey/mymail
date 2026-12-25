package app.smallthings.email.legacy.preferences

import android.util.Base64
import androidx.core.net.toUri
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.preference.DefaultPreferenceChangeBroker
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.update
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.account.FakeStorageBackedAccountManager
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContainKey
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.jdom2.Document
import org.jdom2.input.SAXBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

class BackupSchemaTest : LegacyMailRobolectricTest() {
    @Test
    fun selectedDefaultsMatchTheDeclaredFloorAcrossEveryVersion() {
        val scopes: List<SettingsDescriptions> = listOf(
            GeneralSettingsDescriptions.SETTINGS, AccountSettingsDescriptions.SETTINGS,
            FolderSettingsDescriptions.SETTINGS, IdentitySettingsDescriptions.SETTINGS,
            ServerSettingsDescriptions.SETTINGS,
        )
        assertEquals(listOf(88, 75, 10, 4, 7), scopes.map { it.size })
        for (scope in scopes) {
            for (version in 1..Settings.VERSION + 1) {
                val expected = mutableMapOf<String, Any?>()
                for ((name, history) in scope) {
                    val live = history.floorEntry(version)?.value ?: continue
                    expected[name] = live.getDefaultValue()
                }
                assertEquals(expected, Settings.validate(version, scope, emptyMap(), true))
            }
        }
    }

    @Test
    fun typedStorageAndBackupTextStayDistinct() {
        fun account(version: Int, key: String, value: String) =
            AccountSettingsDescriptions.validate(version, mapOf(key to value), false)
        fun general(key: String, value: String) =
            GeneralSettingsDescriptions.validate(Settings.VERSION, mapOf(key to value))
        assertEquals(true, account(7, "markMessageAsReadOnView", "false")["markMessageAsReadOnView"])
        assertTrue(account(7, "markMessageAsReadOnView", "FALSE").isEmpty())
        assertEquals(24, account(73, "idleRefreshMinutes", "+24")["idleRefreshMinutes"])
        assertTrue(account(74, "idleRefreshMinutes", "+24").isEmpty())
        assertEquals(2, account(119, "deletePolicy", "DELETE")["deletePolicy"])
        assertTrue(account(119, "deletePolicy", "ON_DELETE").isEmpty())
        assertEquals(0xff00ff00.toInt(), general("registeredNameColor", "!00ff00")["registeredNameColor"])
        assertEquals(6, general("messageListPreviewLines", "６")["messageListPreviewLines"])
        assertTrue(general("renderedMessageCacheSizeMiB", "65").isEmpty())
        assertEquals("reply,spam", general("messageActionsOrder", " reply,\tspam ")["messageActionsOrder"])
        val identity = IdentitySettingsDescriptions.validate(119, mapOf("replyTo" to ""), false)
        assertTrue(identity.containsKey("replyTo"))
        assertEquals(null, identity["replyTo"])
        assertFalse(identity.containsKey("signature"))
    }

    @Test
    fun oldServerChoicesRetainTheirVersionSpecificFallbacks() {
        fun read(version: Int, key: String, raw: String) =
            Settings.validate(version, ServerSettingsDescriptions.SETTINGS, mapOf(key to raw), false)
        val security = ServerSettingsDescriptions.CONNECTION_SECURITY
        val auth = ServerSettingsDescriptions.AUTHENTICATION_TYPE
        assertEquals("SSL_TLS_REQUIRED", read(91, security, "invalid")[security])
        assertTrue(read(92, security, "invalid").isEmpty())
        assertEquals("LOGIN", read(93, auth, "LOGIN")[auth])
        assertTrue(read(94, auth, "LOGIN").isEmpty())
        assertTrue(read(94, auth, "NONE").isEmpty())
        assertEquals("NONE", read(95, auth, "NONE")[auth])
    }
}

class FolderSettingsUpgraderTest {
    private val testSubject = FolderSettingsUpgrader(generalSettingsManager = mock())

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `upgrading a folder from version 112 should drop the unified inbox setting`() {
        // Arrange
        val folder = FolderSettingsValidator().validate(
            contentVersion = 112,
            folder = SettingsFile.Folder(
                name = "INBOX",
                settings = mapOf("integrate" to "true", "inTopGroup" to "true"),
            ),
        )

        // Act
        val result = testSubject.upgrade(targetVersion = 113, contentVersion = 112, folder = folder)

        // Assert
        assertThat(result.settings).doesNotContainKey("integrate")
        assertThat(result.settings).contains("inTopGroup" to true)
    }
}

class ImportedAccountPrivacyTest {
    @Test
    fun `account only import inherits immutable globals from its own backup`() {
        val rawGlobal = mutableMapOf("hideUserAgent" to "true", "hideTimeZone" to "true",
            "client_id_preset_key" to "thunderbird_desktop")
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(rawGlobal)
        rawGlobal["hideUserAgent"] = "false"
        rawGlobal["client_id_preset_key"] = "thunderbird_mobile"
        val imported = defaults.apply(account(), null)
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(true)
        assertThat(imported.settings["hideTimeZone"]).isEqualTo(true)
        assertThat(imported.incoming.extras["clientIdPresetKey"]).isEqualTo("thunderbird_desktop")
        assertThat(defaults.apply(imported, null)).isEqualTo(imported)
    }

    @Test
    fun `explicit account false wins over inherited true and upgrader defaults`() {
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(mapOf("hideUserAgent" to "true"))
        val first = defaults.apply(account(), mapOf("hideUserAgent" to "false", "hideTimeZone" to "true"))
        val second = defaults.apply(account(), mapOf("hideUserAgent" to "true", "hideTimeZone" to "false"))
        assertThat(first.settings["hideUserAgent"]).isEqualTo(false)
        assertThat(first.settings["hideTimeZone"]).isEqualTo(true)
        assertThat(second.settings["hideUserAgent"]).isEqualTo(true)
        assertThat(second.settings["hideTimeZone"]).isEqualTo(false)
    }

    @Test
    fun `present invalid boolean uses validator default instead of inheritance`() {
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(mapOf("hideUserAgent" to "true"))
        val imported = defaults.apply(account(), mapOf("hideUserAgent" to "invalid"))
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(false)
    }

    @Test
    fun `custom registration extras and unrelated settings survive import`() {
        val extras = mapOf("clientIdPresetKey" to "custom", "clientIdCustomName" to "Private Mail",
            "clientIdCustomVersion" to "1", "clientIdOauthClientId" to "registered-client",
            "clientIdOauthRedirectUri" to "app.test:/callback", "nullable-extra" to null)
        val original = account().let { it.copy(incoming = it.incoming.copy(extras = extras)) }
        val imported = ImportedAccountPrivacy.fromGlobalSettings(
            mapOf("client_id_preset_key" to "thunderbird_desktop"),
        ).apply(original, null)
        assertThat(imported.incoming.extras).isEqualTo(extras)
        assertThat(imported.settings["opaque-setting"]).isEqualTo("preserved")
        assertThat(imported.outgoing).isEqualTo(original.outgoing)
    }

    @Test
    fun `backup without legacy globals gets concrete mailbox defaults`() {
        val imported = ImportedAccountPrivacy.fromGlobalSettings(null).apply(account(), null)
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(false)
        assertThat(imported.settings["hideTimeZone"]).isEqualTo(false)
        assertThat(imported.incoming.extras["clientIdPresetKey"]).isEqualTo("thunderbird_mobile")
    }

    private fun account(): ValidatedSettings.Account {
        val server = ValidatedSettings.Server("imap", emptyMap(), emptyMap())
        return ValidatedSettings.Account(
            uuid = "synthetic-account", name = "Account", incoming = server, outgoing = server.copy(type = "smtp"),
            settings = mapOf("hideUserAgent" to false, "hideTimeZone" to false, "opaque-setting" to "preserved"),
            identities = emptyList(), folders = emptyList(),
        )
    }
}

class PendingPreferenceImportTest : LegacyMailRobolectricTest() {
    @Test
    fun oldBackupCannotDisableUnifiedInbox() = runTest {
        val fixture = admissionFixture()
        fixture.storage.createStorageEditor().putBoolean("showUnifiedInbox", false).commit()
        assertTrue(fixture.importer().write(mapOf("showUnifiedInbox" to false)))
        assertEquals("true", fixture.storage.values["showUnifiedInbox"])

        for (hide in listOf("true", "false", null)) {
            val backup = hide?.let { mapOf("hideSpecialAccounts" to it) }.orEmpty()
            val validated = GeneralSettingsValidator().validate(68, backup)
            val upgraded = GeneralSettingsUpgrader().upgrade(68, validated)
            assertFalse("hideSpecialAccounts" in upgraded)
            assertEquals(true, upgraded["showUnifiedInbox"])
            assertTrue(fixture.importer().write(upgraded))
            assertFalse("hideSpecialAccounts" in fixture.storage.values)
            assertEquals("true", fixture.storage.values["showUnifiedInbox"])
        }
    }

    @Test
    fun sameKeyImportSupersedesOlderEditAndKeepsDisjointEditInSameSection() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()
        fixture.inbox.update {
            it.copy(isMessageListSenderAboveSubject = !it.isMessageListSenderAboveSubject, isThreadedViewEnabled = !it.isThreadedViewEnabled)
        }

        assertTrue(fixture.importer().write(mapOf("messageListSenderAboveSubject" to initial.isMessageListSenderAboveSubject)))
        val expected = initial.copy(isThreadedViewEnabled = !initial.isThreadedViewEnabled)
        assertEquals(expected, fixture.inbox.getConfig())

        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
        assertEquals(initial.isMessageListSenderAboveSubject.toString(), fixture.storage.values["messageListSenderAboveSubject"])
    }

    @Test
    fun admissionDuringBlockedImportKeepsItsNewerValueWithoutWaitingForDisk() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        fixture.storage.beforeCommit = {
            commitStarted.countDown()
            check(allowCommit.await(10, TimeUnit.SECONDS)) { "Import commit was never released" }
        }
        val importResult = async(Dispatchers.Default) {
            fixture.importer().write(mapOf("threadedView" to initial.isThreadedViewEnabled))
        }

        val expected = initial.copy(isThreadedViewEnabled = !initial.isThreadedViewEnabled)
        try {
            assertTrue(commitStarted.await(10, TimeUnit.SECONDS))
            fixture.inbox.update { it.copy(isThreadedViewEnabled = expected.isThreadedViewEnabled) }
            assertEquals(expected, fixture.inbox.getConfig())
            assertEquals(1L, allowCommit.count)
        } finally {
            allowCommit.countDown()
        }
        assertTrue(importResult.await())
        fixture.storage.beforeCommit = null
        // Awaiting the import can also let the queued test-dispatcher flush run.
        assertEquals(
            initial.isThreadedViewEnabled.toString(),
            fixture.storage.committedBatches.first()["isThreadedViewEnabled"],
        )
        assertEquals(expected, fixture.inbox.getConfig())

        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun aggregateUpdaterPreservesImportAfterItsSnapshot() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()

        fixture.manager.update { snapshot ->
            assertTrue(fixture.importer().write(mapOf("threadedView" to !initial.isThreadedViewEnabled)))
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = !initial.isMessageListSenderAboveSubject,
            )))
        }

        val expected = initial.copy(
            isMessageListSenderAboveSubject = !initial.isMessageListSenderAboveSubject,
            isThreadedViewEnabled = !initial.isThreadedViewEnabled,
        )
        assertEquals(expected, fixture.manager.getConfig().display.inboxSettings)
        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun subgroupUpdateExtensionPreservesImportAfterItsSnapshot() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()

        fixture.inbox.update { snapshot ->
            assertTrue(fixture.importer().write(mapOf("threadedView" to !initial.isThreadedViewEnabled)))
            snapshot.copy(isMessageListSenderAboveSubject = !snapshot.isMessageListSenderAboveSubject)
        }

        val expected = initial.copy(
            isMessageListSenderAboveSubject = !initial.isMessageListSenderAboveSubject,
            isThreadedViewEnabled = !initial.isThreadedViewEnabled,
        )
        assertEquals(expected, fixture.inbox.getConfig())
        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun repeatingTheSameAggregateEditRetriesAfterAFailedCommit() = runTest {
        val fixture = admissionFixture()
        val desired = !fixture.inbox.getConfig().isMessageListSenderAboveSubject

        fixture.storage.commitSucceeds = false
        fixture.manager.update { snapshot ->
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = desired,
            )))
        }
        testScheduler.runCurrent()
        assertEquals(desired, fixture.inbox.getConfig().isMessageListSenderAboveSubject)
        assertEquals(null, fixture.storage.values["messageListSenderAboveSubject"])

        fixture.storage.commitSucceeds = true
        fixture.manager.update { snapshot ->
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = desired,
            )))
        }
        assertEquals(null, fixture.storage.values["messageListSenderAboveSubject"])
        testScheduler.runCurrent()
        assertEquals(desired, fixture.persistedInbox().isMessageListSenderAboveSubject)
        assertEquals(desired.toString(), fixture.storage.values["messageListSenderAboveSubject"])
    }

    @Test
    fun nativeWheelDeclinesImportingKeyButAdmitsDisjointDefaultWithoutWaitingForDisk() = runTest {
        val fixture = admissionFixture()
        val key = InteractionSettingKey.MessageViewPostDeleteAction
        val distinct = InteractionSettingKey.MessageViewPostMarkAsRead
        val initial = fixture.interaction.getConfig()
        assertEquals(null, fixture.storage.values[distinct.value])
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        fixture.storage.beforeCommit = {
            commitStarted.countDown()
            check(allowCommit.await(10, TimeUnit.SECONDS)) { "UI admission waited for a blocked import" }
        }
        val imported = PostRemoveNavigation.ShowNextMessage
        val choice = PostRemoveNavigation.ShowPreviousMessage.name
        val other = PostMarkAsUnreadNavigation.StayOnCurrentMessage
        val importResult = async(Dispatchers.Default) {
            fixture.importer().write(mapOf("messageViewPostDeleteAction" to imported))
        }
        try {
            assertTrue(commitStarted.await(10, TimeUnit.SECONDS))
            fixture.interaction.updateChoice(key) { it.copy(messageViewPostRemoveNavigation = choice) }
            fixture.interaction.updateChoice(distinct) {
                if (it.messageViewPostMarkAsUnreadNavigation == initial.messageViewPostMarkAsUnreadNavigation) {
                    it.copy(messageViewPostMarkAsUnreadNavigation = other)
                } else it
            }
            val state = fixture.interaction.getConfig()
            assertEquals(initial.messageViewPostRemoveNavigation, state.messageViewPostRemoveNavigation)
            assertEquals(other, state.messageViewPostMarkAsUnreadNavigation)
            assertEquals(1L, allowCommit.count)
        } finally {
            allowCommit.countDown()
        }
        assertTrue(importResult.await())
        fixture.storage.beforeCommit = null
        testScheduler.runCurrent()
        assertEquals(imported.name, fixture.storage.values[key.value])
        assertEquals(other.name, fixture.storage.values[distinct.value])
    }

    @Test
    fun unconditionalInteractionEditDuringSameKeyImportSurvivesFlush() = runTest {
        val fixture = admissionFixture()
        val key = InteractionSettingKey.MessageViewPostDeleteAction.value
        val imported = PostRemoveNavigation.ShowNextMessage
        val requested = PostRemoveNavigation.ShowPreviousMessage.name
        fixture.storage.beforeCommit = {
            // Enter the ordinary aggregate writer after the importer has reserved this very key.
            fixture.manager.update { current ->
                current.copy(interaction = current.interaction.copy(messageViewPostRemoveNavigation = requested))
            }
        }
        try {
            assertTrue(fixture.importer().write(mapOf("messageViewPostDeleteAction" to imported)))
        } finally {
            fixture.storage.beforeCommit = null
        }
        assertEquals(imported.name, fixture.storage.committedBatches.first()[key])
        assertEquals(requested, fixture.manager.getConfig().interaction.messageViewPostRemoveNavigation)
        testScheduler.runCurrent()
        assertEquals(requested, fixture.storage.values[key])
    }

    @Test
    fun failedImportReleasesReservationBeforeNextNativeChoice() = runTest {
        val fixture = admissionFixture()
        val key = InteractionSettingKey.MessageViewPostDeleteAction
        val choice = PostRemoveNavigation.ShowPreviousMessage.name
        fixture.storage.commitSucceeds = false
        assertFalse(fixture.importer().write(mapOf("messageViewPostDeleteAction" to PostRemoveNavigation.ShowNextMessage)))
        fixture.storage.commitSucceeds = true
        fixture.interaction.updateChoice(key) {
            check(it.messageViewPostRemoveNavigation == PostRemoveNavigation.ReturnToMessageList.name)
            it.copy(messageViewPostRemoveNavigation = choice)
        }
        testScheduler.runCurrent()
        assertEquals(choice, fixture.storage.values[key.value])
    }

    private fun AdmissionFixture.importer(): GeneralSettingsWriter = GeneralSettingsWriter(storage, manager, broker, journal)

    private fun AdmissionFixture.persistedInbox(): DisplayInboxSettings =
        DefaultDisplayInboxSettingsPreferenceManager(
            logger = TestLogger(),
            storageProvider = storage,
            preferenceChangeBroker = DefaultPreferenceChangeBroker(),
        ).getConfig()
}

class SettingsExporterTest : LegacyMailRobolectricTest() {
    private val contentResolver = RuntimeEnvironment.getApplication().contentResolver
    private val storageProvider: StorageProvider by inject()
    private val accountManager: LegacyAccountManager by inject()
    private val folderSettingsProvider: FolderSettingsProvider by inject()
    private val folderQueryRepository: FolderQueryRepository by inject()
    private val accountManagerModule = module {
        single<LegacyAccountManager> {
            FakeStorageBackedAccountManager(
                storageProvider = get<StorageProvider>(),
                accountStorageHandler = get<AccountStorageHandler>(),
                accountDefaultsProvider = get<AccountDefaultsProvider>(),
            )
        }
    }
    private val settingsExporter by lazy {
        SettingsExporter(
            contentResolver,
            accountManager,
            storageProvider,
            folderSettingsProvider,
            folderQueryRepository,
            notificationSettingsUpdater = mock(),
            filePrefixProvider = mock(),
        )
    }

    @Before
    fun setUp() {
        loadKoinModules(accountManagerModule)
    }

    @Test
    fun exportPreferences_canonicalizesComposeAndContactColorWithoutChangingStoredChoices() = runTest {
        storageProvider.createStorageEditor()
            .putString("showComposeButtonOnMessageList", "false")
            .putString("showStarredCount", "false")
            .putString("messageListStars", "false")
            .putString("colorizeMissingContactPictures", "false")
            .putString("showContactPicture", "false")
            .putString("messageViewFixedWidthFont", "true")
            .putString("messageViewBodyContentType", "TEXT_PLAIN")
            .putString("changeRegisteredNameColor", "true")
            .putString("registeredNameColor", "-65536")
            .commit()

        val values = exportPreferences(true, emptySet()).rootElement.getChild("global").getChildren("value")
            .associate { it.getAttributeValue("key") to it.text }

        assertThat(values["showComposeButtonOnMessageList"]).isEqualTo("true")
        assertThat(values["showStarredCount"]).isEqualTo("true")
        assertThat(values["messageListStars"]).isEqualTo("true")
        assertThat(values["colorizeMissingContactPictures"]).isEqualTo("true")
        assertThat(values["showContactPicture"]).isEqualTo("false")
        assertThat(values["messageViewFixedWidthFont"]).isEqualTo("false")
        assertThat(values["messageViewBodyContentType"]).isEqualTo("TEXT_HTML")
        assertThat(values["changeRegisteredNameColor"]).isEqualTo("false")
        assertThat(values["registeredNameColor"]).isEqualTo("#ff0000")
        assertThat(storageProvider.storage.getAll()["showComposeButtonOnMessageList"]).isEqualTo("false")
        assertThat(storageProvider.storage.getAll()["changeRegisteredNameColor"]).isEqualTo("true")
        assertThat(storageProvider.storage.getAll()["registeredNameColor"]).isEqualTo("-65536")
    }

    @Test
    fun exportPreferences_canonicalizesNotificationPrivacyWhileKeepingLegacyWireKeys() = runTest {
        storageProvider.createStorageEditor()
            .putString("quietTimeEnabled", "true")
            .putString("notificationDuringQuietTimeEnabled", "false")
            .putString("lockScreenNotificationVisibility", "EVERYTHING")
            .putString("notificationQuickDelete", "NEVER")
            .putString("quietTimeStarts", "23:45")
            .putString("quietTimeEnds", "08:15")
            .commit()

        val document = exportPreferences(true, emptySet())
        val values = document.rootElement.getChild("global").getChildren("value")
            .associate { it.getAttributeValue("key") to it.text }

        assertThat(document.rootElement.name).isEqualTo("k9settings")
        assertThat(values["quietTimeEnabled"]).isEqualTo("false")
        assertThat(values["notificationDuringQuietTimeEnabled"]).isEqualTo("true")
        assertThat(values["lockScreenNotificationVisibility"]).isEqualTo("MESSAGE_COUNT")
        assertThat(values["notificationQuickDelete"]).isEqualTo("NEVER")
        assertThat(values["quietTimeStarts"]).isEqualTo("23:45")
        assertThat(values["quietTimeEnds"]).isEqualTo("08:15")
        assertThat(storageProvider.storage.getAll()["quietTimeEnabled"]).isEqualTo("true")
    }

    @Test
    fun exportPreferences_producesXML() = runTest {
        val document = exportPreferences(false, emptySet())

        assertThat(document.rootElement.name).isEqualTo("k9settings")
    }

    @Test
    fun exportPreferences_setsVersionToLatest() = runTest {
        val document = exportPreferences(false, emptySet())

        assertThat(document.rootElement.getAttributeValue("version")).isEqualTo(Settings.VERSION.toString())
    }

    @Test
    fun exportPreferences_setsFormatTo1() = runTest {
        val document = exportPreferences(false, emptySet())

        assertThat(document.rootElement.getAttributeValue("format")).isEqualTo("1")
    }

    @Test
    fun exportPreferences_exportsGlobalSettingsWhenRequested() = runTest {
        val document = exportPreferences(true, emptySet())

        assertThat(document.rootElement.getChild("global")).isNotNull()
    }

    @Test
    fun exportPreferences_ignoresGlobalSettingsWhenRequested() = runTest {
        val document = exportPreferences(false, emptySet())

        assertThat(document.rootElement.getChild("global")).isNull()
    }

    @Test
    fun exportPreferences_roundTripsCurrentPushFolderLimit() = runTest {
        val accountUuid = saveAccount(avatarType = AvatarTypeDto.MONOGRAM)
        val accountId = AccountIdFactory.of(accountUuid)
        checkNotNull(accountManager.updateSync(accountId) { it.copy(maxPushFolders = 1000) })

        val document = exportPreferences(false, setOf(accountUuid))
        val accountSettings = document.rootElement.getChild("accounts").getChild("account").getChild("settings")
        val value = accountSettings.getChildren("value")
            .single { it.getAttributeValue("key") == "maxPushFolders" }.text

        assertThat(value).isEqualTo("1000")
        assertThat(AccountSettingsDescriptions.validate(Settings.VERSION, mapOf("maxPushFolders" to value), false)["maxPushFolders"])
            .isEqualTo(1000)
        assertThat(AccountSettingsDescriptions.validate(116, mapOf("maxPushFolders" to "20"), false)["maxPushFolders"])
            .isEqualTo(20)
        assertThat(AccountSettingsDescriptions.validate(Settings.VERSION, mapOf("maxPushFolders" to "1001"), false)["maxPushFolders"])
            .isNull()
    }

    @Test
    fun exportPreferences_includesAvatarImageForImageAvatar() = runTest {
        val avatarUri = "content://test/avatar".toUri()
        val imageBytes = byteArrayOf(1, 2, 3, 4)
        val expectedEncoded = Base64.encodeToString(imageBytes, Base64.NO_WRAP)

        shadowOf(contentResolver).registerInputStream(avatarUri, imageBytes.inputStream())
        val accountUuid = saveAccount(avatarType = AvatarTypeDto.IMAGE, avatarImageUri = avatarUri.toString())

        val document = exportPreferences(false, setOf(accountUuid))

        val account = document.rootElement.getChild("accounts").getChild("account")
        val avatarImage = account.getChild("avatar-image")
        assertThat(avatarImage).isNotNull()
        assertThat(avatarImage.text).isEqualTo(expectedEncoded)
    }

    @Test
    fun exportPreferences_writesEffectiveFixedAccountValuesWithoutChangingStoredPreferences() = runTest {
        val id = saveAccount(avatarType = AvatarTypeDto.MONOGRAM)
        storageProvider.createStorageEditor()
            .putString("$id.markMessageAsReadOnView", "false")
            .putString("$id.markMessageAsReadOnDelete", "false")
            .putString("$id.idleRefreshMinutes", "6")
            .putString("$id.displayCount", "25")
            .putString("$id.alwaysShowCcBcc", "true")
            .putString("$id.quotePrefix", "| ")
            .putString("$id.defaultQuotedTextShown", "false")
            .putString("$id.replyAfterQuote", "true")
            .putString("$id.stripSignature", "false")
            .putString("$id.notifyContactsMailOnly", "true")
            .putString("$id.ignoreChatMessages", "true")
            .putString("$id.messageReadReceipt", "true")
            .putString("$id.maximumPolledMessageAge", "7")
            .putString("$id.automaticCheckIntervalMinutes", "30")
            .commit()

        val document = exportPreferences(false, setOf(id))
        val values = document.rootElement.getChild("accounts").getChild("account").getChild("settings")
            .getChildren("value").associate { it.getAttributeValue("key") to it.text }

        assertThat(values["markMessageAsReadOnView"]).isEqualTo("true")
        assertThat(values["markMessageAsReadOnDelete"]).isEqualTo("true")
        assertThat(values["idleRefreshMinutes"]).isEqualTo("24")
        assertThat(values["displayCount"]).isEqualTo("0")
        assertThat(values["alwaysShowCcBcc"]).isEqualTo("false")
        assertThat(values["quotePrefix"]).isEqualTo(">")
        assertThat(values["defaultQuotedTextShown"]).isEqualTo("true")
        assertThat(values["replyAfterQuote"]).isEqualTo("false")
        assertThat(values["stripSignature"]).isEqualTo("true")
        assertThat(values["notifyContactsMailOnly"]).isEqualTo("false")
        assertThat(values["ignoreChatMessages"]).isEqualTo("false")
        assertThat(values["messageReadReceipt"]).isEqualTo("false")
        assertThat(values["maximumPolledMessageAge"]).isEqualTo("-1")
        assertThat(values["automaticCheckIntervalMinutes"]).isEqualTo("30")
        assertThat(storageProvider.storage.getStringOrNull("$id.markMessageAsReadOnDelete")).isEqualTo("false")
        assertThat(storageProvider.storage.getStringOrNull("$id.idleRefreshMinutes")).isEqualTo("6")
        assertThat(storageProvider.storage.getStringOrNull("$id.maximumPolledMessageAge")).isEqualTo("7")
        assertThat(storageProvider.storage.getStringOrNull("$id.displayCount")).isEqualTo("25")
        assertThat(storageProvider.storage.getStringOrNull("$id.alwaysShowCcBcc")).isEqualTo("true")
        assertThat(storageProvider.storage.getStringOrNull("$id.quotePrefix")).isEqualTo("| ")
        assertThat(storageProvider.storage.getStringOrNull("$id.defaultQuotedTextShown")).isEqualTo("false")
        assertThat(storageProvider.storage.getStringOrNull("$id.replyAfterQuote")).isEqualTo("true")
        assertThat(storageProvider.storage.getStringOrNull("$id.stripSignature")).isEqualTo("false")
        assertThat(storageProvider.storage.getStringOrNull("$id.notifyContactsMailOnly")).isEqualTo("true")
        assertThat(storageProvider.storage.getStringOrNull("$id.ignoreChatMessages")).isEqualTo("true")
        assertThat(storageProvider.storage.getStringOrNull("$id.messageReadReceipt")).isEqualTo("true")
    }

    @Test
    fun exportPreferences_omitsAvatarImageForMonogramAvatar() = runTest {
        val accountUuid = saveAccount(avatarType = AvatarTypeDto.MONOGRAM, avatarMonogram = "XX")

        val document = exportPreferences(false, setOf(accountUuid))
        val exported = document.rootElement.getChild("accounts").getChild("account")
        assertThat(exported.getChild("avatar-image")).isNull()
    }

    @Test
    fun exportPreferences_omitsAvatarImageForImagePlaceholderUri() = runTest {
        val accountUuid = saveAccount(
            avatarType = AvatarTypeDto.IMAGE,
            avatarImageUri = AvatarDto.PLACEHOLDER_IMAGE_URI,
        )

        val document = exportPreferences(false, setOf(accountUuid))
        val exported = document.rootElement.getChild("accounts").getChild("account")
        assertThat(exported.getChild("avatar-image")).isNull()
    }

    @Test
    fun exportPreferences_omitsAvatarImageForImageWithNullUri() = runTest {
        val accountUuid = saveAccount(avatarType = AvatarTypeDto.IMAGE)

        val document = exportPreferences(false, setOf(accountUuid))
        val exported = document.rootElement.getChild("accounts").getChild("account")
        assertThat(exported.getChild("avatar-image")).isNull()
    }

    @Test
    fun exportPreferences_omitsAvatarImageForIconAvatar() = runTest {
        val accountUuid = saveAccount(avatarType = AvatarTypeDto.ICON, avatarIconName = "star")

        val document = exportPreferences(false, setOf(accountUuid))
        val exported = document.rootElement.getChild("accounts").getChild("account")
        assertThat(exported.getChild("avatar-image")).isNull()
    }


    private fun exportPreferences(globalSettings: Boolean, accounts: Set<String>): Document = runBlocking {
        ByteArrayOutputStream().use { outputStream ->
            settingsExporter.exportPreferences(outputStream, globalSettings, accounts, includePasswords = false)
            parseXml(outputStream.toByteArray())
        }
    }

    private fun parseXml(xml: ByteArray): Document {
        return SAXBuilder().build(xml.inputStream())
    }

    private fun saveAccount(
        avatarType: AvatarTypeDto,
        avatarMonogram: String? = null,
        avatarImageUri: String? = null,
        avatarIconName: String? = null,
    ): String {
        val accountId = AccountIdFactory.create()
        val account = LegacyAccount(
            id = accountId,
            name = "Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Account",
                color = 0,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = avatarType,
                    avatarMonogram = avatarMonogram,
                    avatarImageUri = avatarImageUri,
                    avatarIconName = avatarIconName,
                ),
            ),
            incomingServerSettings = SERVER_SETTINGS,
            outgoingServerSettings = SERVER_SETTINGS,
            identities = listOf(Identity(email = "user@example.com")),
        )
        accountManager.createSync(account)
        return accountId.toString()
    }

    companion object {
        private val SERVER_SETTINGS = ServerSettings(
            type = Protocols.IMAP,
            host = "irrelevant",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = null,
            clientCertificateAlias = null,
        )
    }
}
