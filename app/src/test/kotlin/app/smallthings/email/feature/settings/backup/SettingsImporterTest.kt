package app.smallthings.email.legacy.preferences

import app.smallthings.email.compat.legacy.di.DI.get
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.first
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import com.eygraber.uri.Uri
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.account.storageBackedImportAccountModule
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import org.junit.Before
import org.junit.Test
import net.thunderbird.components.core.logging.Logger
import org.koin.core.context.loadKoinModules
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class SettingsImporterTest : LegacyMailRobolectricTest() {
    private lateinit var settingsImporter: SettingsImporter

    @Before
    fun setUp() {
        loadKoinModules(storageBackedImportAccountModule)
        settingsImporter = SettingsImporter(
            settingsFileParser = get(),
            generalSettingsValidator = get(),
            accountSettingsValidator = get(),
            generalSettingsUpgrader = get(),
            accountSettingsWriter = get(),
            accountSettingsUpgrader = get(),
            generalSettingsWriter = get(),
        )
    }

    @Test
    fun historicLanguageOverrideImportsAsSystemDefaultAlongsideOtherSettings() = runTest {
        val input = """
            <k9settings format="1" version="${Settings.VERSION}">
              <global><value key="language">fr</value><value key="messageListPreviewLines">4</value></global>
            </k9settings>
        """.trimIndent().byteInputStream()
        val result = settingsImporter.importSettings(input, globalSettings = true, accountUuids = emptyList())
        assertThat(result.globalSettings).isTrue()
        val stored = get<StorageProvider>().storage
        assertThat(stored.getString("language")).isEqualTo("")
        assertThat(stored.getString("messageListPreviewLines")).isEqualTo("4")
        val language = GeneralSettingsDescriptions.SETTINGS.getValue("language").lastEntry().value
        @Suppress("UNCHECKED_CAST")
        val wire = language as Settings.SettingsDescription<String>
        assertThat(wire.toPrettyString(wire.fromString("fr"))).isEqualTo("default")
    }

    @Test
    fun historicDensityTokensImportAndExportAsCompact() = runTest {
        val key = "messageListDensity"
        val versions = GeneralSettingsDescriptions.SETTINGS.getValue(key)
        assertThat(versions.keys.toList()).isEqualTo(listOf(86))
        val wire = versions.getValue(86) as Settings.EnumSetting<*>
        assertThat(wire.defaultValue).isEqualTo(UiDensity.Default)
        assertThat(wire.fromPrettyString("Compact")).isEqualTo(UiDensity.Compact)
        assertThat(wire.fromPrettyString("Default")).isEqualTo(UiDensity.Default)
        assertThat(wire.fromPrettyString("Relaxed")).isEqualTo(UiDensity.Relaxed)

        val input = """
            <k9settings format="1" version="86">
              <global><value key="$key">Relaxed</value><value key="messageListPreviewLines">4</value></global>
            </k9settings>
        """.trimIndent().byteInputStream()
        val result = settingsImporter.importSettings(input, globalSettings = true, accountUuids = emptyList())
        assertThat(result.globalSettings).isTrue()
        val provider = get<StorageProvider>()
        assertThat(provider.storage.getString(key)).isEqualTo("Compact")
        assertThat(provider.storage.getString("messageListPreviewLines")).isEqualTo("4")

        assertThat(provider.createStorageEditor().putString(key, "Relaxed").commit()).isTrue()
        val output = ByteArrayOutputStream()
        SettingsExporter(
            contentResolver = org.robolectric.RuntimeEnvironment.getApplication().contentResolver,
            accountManager = get(),
            storageProvider = provider,
            folderSettingsProvider = get(),
            folderQueryRepository = get(),
            notificationSettingsUpdater = mock(),
            filePrefixProvider = mock(),
        ).exportPreferences(output, includeGlobals = true, accountUuids = emptySet(), includePasswords = false)
        assertThat(output.toString()).contains("<value key=\"$key\">Compact</value>")
        assertThat(provider.storage.getString(key)).isEqualTo("Relaxed")
    }

    @Test
    fun importDiagnosticsExcludePrivateXmlData() = runTest {
        val accountUuid = UUID.randomUUID().toString()
        val privateAccountName = "synthetic-private-account"
        val privateDuplicateValue = "synthetic-private-duplicate"
        val privateInvalidValue = "synthetic-private-invalid"
        val invalidUuid = "synthetic-private-invalid-uuid"
        val input = """
            <k9settings format="1" version="${Settings.VERSION}">
              <global>
                <value key="confirmDelete">false</value>
                <value key="confirmDelete">$privateDuplicateValue</value>
                <value key="confirmSpam">$privateInvalidValue</value>
              </global>
              <accounts>
                <account uuid="$accountUuid"><name>$privateAccountName</name></account>
                <account uuid="$invalidUuid"><name>Ignored</name></account>
              </accounts>
            </k9settings>
        """.trimIndent().byteInputStream()
        val logger = mock<Logger>()
        val previousLogger = Log.logger
        val results = try {
            Log.logger = logger
            settingsImporter.importSettings(input, globalSettings = true, accountUuids = listOf(accountUuid))
        } finally {
            Log.logger = previousLogger
        }

        assertThat(results.globalSettings).isTrue()
        assertThat(results.importedAccounts).isEmpty()
        assertThat(results.erroneousAccounts.single().name).isEqualTo(privateAccountName)
        val arguments = mockingDetails(logger).invocations
            .filter { it.arguments.firstOrNull() in setOf("Settings", "SettingsFileParser", "SettingsImporter") }
            .flatMap { it.arguments.toList() }
        assertThat(arguments.any { it is Throwable }).isFalse()
        val messages = arguments.filterIsInstance<Function0<*>>().map { it.invoke().toString() }
        assertThat(messages.any { it.contains("Ignoring duplicate backup setting") }).isTrue()
        assertThat(messages.any { it.contains("has an invalid value") }).isTrue()
        assertThat(messages.any { it.contains("A backup account has invalid settings") }).isTrue()
        for (marker in listOf(privateAccountName, privateDuplicateValue, privateInvalidValue, invalidUuid, accountUuid)) {
            assertThat(messages.any { marker in it }).isFalse()
        }
    }

    @Test
    fun retainedAndImportedFontsSurviveOrdinarySortSavesWithoutOpeningHome() = runTest {
        val provider = get<StorageProvider>()
        val fonts = LegacyMail.fontSizes
        val priorSubject = fonts.messageListSubject
        val priorCompose = fonts.messageComposeInput
        val priorSort = LegacyMail.sortType
        val manager = get<DefaultGeneralSettingsManager>()
        suspend fun saveSort(sort: SortType) {
            LegacyMail.sortType = sort
            manager.saveSettingsAsync()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5000) {
                    while (provider.storage.getStringOrNull("sortTypeEnum") != sort.name) kotlinx.coroutines.delay(10)
                }
            }
        }
        try {
            provider.createStorageEditor().putInt("fontSizeMessageListSubject", FontSizes.SMALL)
                .putInt("fontSizeMessageComposeInput", FontSizes.LARGE).commit()
            fonts.messageListSubject = FontSizes.FONT_DEFAULT
            fonts.messageComposeInput = FontSizes.MEDIUM
            manager.loadSettings()
            assertThat(fonts.messageListSubject).isEqualTo(FontSizes.SMALL)
            saveSort(SortType.SORT_SUBJECT)
            assertThat(provider.storage.getInt("fontSizeMessageComposeInput", -1)).isEqualTo(FontSizes.LARGE)

            val input = """
                <k9settings format="1" version="${Settings.VERSION}">
                  <global><value key="fontSizeMessageListSubject">large</value></global>
                </k9settings>
            """.trimIndent().byteInputStream()
            assertThat(settingsImporter.importSettings(input, globalSettings = true, accountUuids = emptyList()).globalSettings).isTrue()
            assertThat(fonts.messageListSubject).isEqualTo(FontSizes.FONT_20SP)
            saveSort(SortType.SORT_DATE)
            assertThat(provider.storage.getInt("fontSizeMessageListSubject", -1)).isEqualTo(FontSizes.FONT_20SP)
            assertThat(provider.storage.getInt("fontSizeMessageComposeInput", -1)).isEqualTo(FontSizes.LARGE)
        } finally {
            fonts.messageListSubject = priorSubject
            fonts.messageComposeInput = priorCompose
            LegacyMail.sortType = priorSort
        }
    }

    @Test
    fun `import cannot hide compose or override native contact name colors`() = runTest {
        val input = """
            <k9settings format="1" version="${Settings.VERSION}">
              <global>
                <value key="showComposeButtonOnMessageList">false</value>
                <value key="messageListSenderAboveSubject">true</value>
                <value key="showStarredCount">false</value>
                <value key="messageListStars">false</value>
                <value key="colorizeMissingContactPictures">false</value>
                <value key="showContactPicture">false</value>
                <value key="messageViewFixedWidthFont">true</value>
                <value key="messageViewBodyContentType">TEXT_PLAIN</value>
                <value key="changeRegisteredNameColor">true</value>
                <value key="registeredNameColor">#ff0000</value>
                <value key="confirmDelete">true</value>
              </global>
            </k9settings>
        """.trimIndent().byteInputStream()

        val result = settingsImporter.importSettings(input, globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        val values = get<StorageProvider>().storage.getAll()
        assertThat(values["showComposeButtonOnMessageList"]).isEqualTo("true")
        assertThat(values["showStarredCount"]).isEqualTo("true")
        assertThat(values["messageListStars"]).isEqualTo("true")
        assertThat(values["colorizeMissingContactPictures"]).isEqualTo("true")
        assertThat(values["showContactPicture"]).isEqualTo("false")
        assertThat(values["messageViewFixedWidthFont"]).isEqualTo("false")
        assertThat(values["messageViewBodyContentType"]).isEqualTo("TEXT_HTML")
        assertThat(values["changeRegisteredNameColor"]).isEqualTo("false")
        assertThat(values["registeredNameColor"]).isEqualTo("-65536")
        assertThat(values["confirmDelete"]).isEqualTo("true")
        assertThat(get<DisplayInboxSettingsPreferenceManager>().getConfig().isMessageListSenderAboveSubject).isTrue()
        assertThat(get<MessageListPreferencesManager>().getConfig().isShowContactPicture).isFalse()
    }

    @Test
    fun `imported notification choices cannot restore app quiet time or lockscreen content`() = runTest {
        val storageProvider = get<StorageProvider>()
        storageProvider.createStorageEditor()
            .putString("isSummaryDeleteActionEnabled", "false")
            .putString("showContactPictureInNotification", "false")
            .commit()
        val inputStream = """
            <k9settings format="1" version="VERSION">
              <global>
                <value key="quietTimeEnabled">true</value>
                <value key="notificationDuringQuietTimeEnabled">false</value>
                <value key="quietTimeStarts">23:45</value>
                <value key="quietTimeEnds">08:15</value>
                <value key="lockScreenNotificationVisibility">EVERYTHING</value>
                <value key="notificationQuickDelete">NEVER</value>
                <value key="confirmDelete">false</value>
              </global>
              <accounts />
            </k9settings>
        """.trimIndent().replace("VERSION", Settings.VERSION.toString()).byteInputStream()

        val result = settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        val values = storageProvider.storage.getAll()
        assertThat(values["quietTimeEnabled"]).isEqualTo("false")
        assertThat(values["notificationDuringQuietTimeEnabled"]).isEqualTo("true")
        assertThat(values["isSummaryDeleteActionEnabled"]).isEqualTo("true")
        assertThat(values["showContactPictureInNotification"]).isEqualTo("true")
        assertThat(values["lockScreenNotificationVisibility"]).isEqualTo("MESSAGE_COUNT")
        assertThat(values["notificationQuickDelete"]).isEqualTo("NEVER")
        assertThat(values["quietTimeStarts"]).isEqualTo("23:45")
        assertThat(values["quietTimeEnds"]).isEqualTo("08:15")
        assertThat(values["confirmDelete"]).isEqualTo("false")
    }

    @Test
    fun `importSettings() should throw on empty file`() = runTest {
        val inputStream = "".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throw on missing format attribute`() = runTest {
        val inputStream = """<k9settings version="1"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throw on invalid format attribute value`() = runTest {
        val inputStream = """<k9settings version="1" format="A"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throw on invalid format version`() = runTest {
        val inputStream = """<k9settings version="1" format="0"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throw on missing version attribute`() = runTest {
        val inputStream = """<k9settings format="1"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throws on invalid version attribute value`() = runTest {
        val inputStream = """<k9settings format="1" version="A"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @Test
    fun `importSettings() should throw on invalid version`() = runTest {
        val inputStream = """<k9settings format="1" version="0"></k9settings>""".byteInputStream()
        val accountUuids = emptyList<String>()

        assertFailure {
            settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Suppress("LongMethod")
    @Test
    fun `importSettings() should disable accounts needing passwords`() = runTest(UnconfinedTestDispatcher()) {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <incoming-server type="IMAP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@gmail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </incoming-server>
                  <outgoing-server type="SMTP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@googlemail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </outgoing-server>
                  <settings>
                    <value key="a">b</value>
                  </settings>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()
        val accountUuids = listOf(accountUuid)

        val accountManager = get<LegacyAccountManager>()
        accountManager.findAll() // Initialize the account cache before importing.

        val results = settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)
        val importedAccount = requireNotNull(accountManager.findById(AccountIdFactory.of(accountUuid)))
        assertThat(importedAccount.profile.name).isEqualTo("Account")
        assertThat(importedAccount.identities.single().email).isEqualTo("user@gmail.com")
        val output = ByteArrayOutputStream()
        SettingsExporter(
            contentResolver = org.robolectric.RuntimeEnvironment.getApplication().contentResolver,
            accountManager = accountManager,
            storageProvider = get(),
            folderSettingsProvider = get(),
            folderQueryRepository = get<FolderQueryRepository>(),
            notificationSettingsUpdater = mock(),
            filePrefixProvider = mock(),
        ).exportPreferences(output, includeGlobals = false, accountUuids = setOf(accountUuid), includePasswords = false)
        assertThat(output.toString()).contains("key=\"notifyNewMail\"")

        assertThat(results).all {
            prop(ImportResults::erroneousAccounts).isEmpty()
            prop(ImportResults::importedAccounts).all {
                hasSize(1)
                first().all {
                    prop(AccountDescriptionPair::imported).all {
                        prop(AccountDescription::uuid).isEqualTo(accountUuid)
                        prop(AccountDescription::name).isEqualTo("Account")
                    }
                    prop(AccountDescriptionPair::incomingPasswordNeeded).isTrue()
                    prop(AccountDescriptionPair::outgoingPasswordNeeded).isTrue()
                }
            }
        }
    }

    @Test
    fun `import skips global settings when only accounts were requested`() = runTest {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <incoming-server type="IMAP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@gmail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </incoming-server>
                  <outgoing-server type="SMTP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@googlemail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </outgoing-server>
                  <settings>
                    <value key="a">b</value>
                  </settings>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()
        val accountUuids = listOf("uuid-1")

        val results = settingsImporter.importSettings(inputStream, globalSettings = false, accountUuids)

        assertThat(results.globalSettings).isFalse()
    }

    @Test
    fun `import reports restored global settings when selected`() = runTest {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="101">
            <global>
                <value key="confirmDelete">false</value>
                <value key="changeRegisteredNameColor">false</value>
                <value key="confirmSpam">false</value>
              </global>
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <incoming-server type="IMAP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@gmail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </incoming-server>
                  <outgoing-server type="SMTP">
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <username>user@googlemail.com</username>
                    <authentication-type>CRAM_MD5</authentication-type>
                    <host>googlemail.com</host>
                  </outgoing-server>
                  <settings>
                    <value key="a">b</value>
                  </settings>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()
        val accountUuids = listOf("uuid-1")

        val results = settingsImporter.importSettings(inputStream, globalSettings = true, accountUuids)

        assertThat(results.globalSettings).isTrue()
    }

    @Test
    fun `getImportStreamContents() should return list of accounts`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = settingsImporter.getImportStreamContents(inputStream)

        assertThat(results).all {
            prop(ImportContents::globalSettings).isFalse()
            prop(ImportContents::accounts).all {
                hasSize(1)
                first().all {
                    prop(AccountDescription::uuid).isEqualTo(accountUuid)
                    prop(AccountDescription::name).isEqualTo("Account")
                }
            }
        }
    }

    @Test
    fun `getImportStreamContents() should return email address as account name when no account name provided`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name></name>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = settingsImporter.getImportStreamContents(inputStream)

        assertThat(results).all {
            prop(ImportContents::globalSettings).isFalse()
            prop(ImportContents::accounts).all {
                hasSize(1)
                first().all {
                    prop(AccountDescription::uuid).isEqualTo(accountUuid)
                    prop(AccountDescription::name).isEqualTo("user@gmail.com")
                }
            }
        }
    }

    @Test
    fun `getImportStreamContents() should throw when no setting is present in inputStream`() {
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        assertFailure {
            settingsImporter.getImportStreamContents(inputStream)
        }.isInstanceOf<SettingsImportExportException>()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `importSettings() should import avatar image`() = runTest(UnconfinedTestDispatcher()) {
        val tinyAvatar =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
        val newAvatarUri = Uri.parse("file:///data/account_avatars/imported.png")
        whenever { get<AvatarImageRepository>().update(any(), any()) }.thenReturn(newAvatarUri)

        val accountUuid = UUID.randomUUID().toString()
        val inputStream = avatarAccountXml(
            accountUuid = accountUuid,
            settingsValues = """<value key="avatarType">IMAGE</value>""",
            avatarImageElement = "<avatar-image>$tinyAvatar</avatar-image>",
        ).byteInputStream()

        val results = settingsImporter.importSettings(inputStream, globalSettings = false, listOf(accountUuid))

        assertThat(results.erroneousAccounts).isEmpty()
        assertThat(results.importedAccounts).hasSize(1)

        val account = importedAccount(results)
        assertThat(account.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.IMAGE)
        assertThat(account.profile.avatar.avatarImageUri).isEqualTo(newAvatarUri.toString())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `importSettings() should keep placeholder uri for image avatar without image`() =
        runTest(UnconfinedTestDispatcher()) {
            stubAvatarDecoding()

            val accountUuid = UUID.randomUUID().toString()
            val inputStream = avatarAccountXml(
                accountUuid = accountUuid,
                settingsValues = """
                    <value key="avatarType">IMAGE</value>
                    <value key="avatarImageUri">${AvatarDto.PLACEHOLDER_IMAGE_URI}</value>
                """.trimIndent(),
            ).byteInputStream()

            val results = settingsImporter.importSettings(inputStream, globalSettings = false, listOf(accountUuid))

            assertThat(results.erroneousAccounts).isEmpty()
            assertThat(results.importedAccounts).hasSize(1)

            val account = importedAccount(results)
            assertThat(account.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.IMAGE)
            assertThat(account.profile.avatar.avatarImageUri).isEqualTo(AvatarDto.PLACEHOLDER_IMAGE_URI)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `importSettings() should not set avatar uri for image avatar with null uri`() =
        runTest(UnconfinedTestDispatcher()) {
            stubAvatarDecoding()

            val accountUuid = UUID.randomUUID().toString()
            val inputStream = avatarAccountXml(
                accountUuid = accountUuid,
                settingsValues = """<value key="avatarType">IMAGE</value>""",
            ).byteInputStream()

            val results = settingsImporter.importSettings(inputStream, globalSettings = false, listOf(accountUuid))

            assertThat(results.erroneousAccounts).isEmpty()
            assertThat(results.importedAccounts).hasSize(1)

            val account = importedAccount(results)
            assertThat(account.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.IMAGE)
            assertThat(account.profile.avatar.avatarImageUri).isEqualTo(null)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `importSettings() should not decode avatar image for monogram avatar`() =
        runTest(UnconfinedTestDispatcher()) {
            stubAvatarDecoding()

            val accountUuid = UUID.randomUUID().toString()
            val inputStream = avatarAccountXml(
                accountUuid = accountUuid,
                settingsValues = """
                    <value key="avatarType">MONOGRAM</value>
                    <value key="avatarMonogram">AB</value>
                """.trimIndent(),
                avatarImageElement = "<avatar-image>a</avatar-image>",
            ).byteInputStream()

            val results = settingsImporter.importSettings(inputStream, globalSettings = false, listOf(accountUuid))

            assertThat(results.erroneousAccounts).isEmpty()
            assertThat(results.importedAccounts).hasSize(1)

            val account = importedAccount(results)
            assertThat(account.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.MONOGRAM)
            assertThat(account.profile.avatar.avatarMonogram).isEqualTo("AB")
            assertThat(account.profile.avatar.avatarImageUri).isEqualTo(null)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `importSettings() should not decode avatar image for icon avatar`() =
        runTest(UnconfinedTestDispatcher()) {
            stubAvatarDecoding()

            val accountUuid = UUID.randomUUID().toString()
            val inputStream = avatarAccountXml(
                accountUuid = accountUuid,
                settingsValues = """
                    <value key="avatarType">ICON</value>
                    <value key="avatarIconName">star</value>
                """.trimIndent(),
                avatarImageElement = "<avatar-image>a</avatar-image>",
            ).byteInputStream()

            val results = settingsImporter.importSettings(inputStream, globalSettings = false, listOf(accountUuid))

            assertThat(results.erroneousAccounts).isEmpty()
            assertThat(results.importedAccounts).hasSize(1)

            val account = importedAccount(results)
            assertThat(account.profile.avatar.avatarType).isEqualTo(AvatarTypeDto.ICON)
            assertThat(account.profile.avatar.avatarIconName).isEqualTo("star")
            assertThat(account.profile.avatar.avatarImageUri).isEqualTo(null)
        }

    /**
     * Stubs avatar decoding so that if it were (wrongly) triggered, the resulting uri would differ from the
     * expected value, making the test fail instead of silently passing.
     */
    private fun stubAvatarDecoding() {
        val decodedUri = Uri.parse("file:///data/account_avatars/should_not_be_used.png")
        whenever { get<AvatarImageRepository>().update(any(), any()) }.thenReturn(decodedUri)
    }

    private fun importedAccount(results: ImportResults) =
        requireNotNull(
            get<LegacyAccountManager>().findById(AccountIdFactory.of(results.importedAccounts.first().imported.uuid)),
        )

    private fun avatarAccountXml(
        accountUuid: String,
        settingsValues: String,
        avatarImageElement: String = "",
    ): String =
        """
        <k9settings format="1" version="${Settings.VERSION}">
          <accounts>
            <account uuid="$accountUuid">
              <name>Account</name>
              <incoming-server type="IMAP">
                <connection-security>SSL_TLS_REQUIRED</connection-security>
                <username>user@gmail.com</username>
                <authentication-type>PLAIN</authentication-type>
                <host>imap.gmail.com</host>
              </incoming-server>
              <outgoing-server type="SMTP">
                <connection-security>SSL_TLS_REQUIRED</connection-security>
                <username>user@gmail.com</username>
                <authentication-type>PLAIN</authentication-type>
                <host>smtp.gmail.com</host>
              </outgoing-server>
              <settings>
                $settingsValues
              </settings>
              <identities>
                <identity>
                  <email>user@gmail.com</email>
                </identity>
              </identities>
              $avatarImageElement
            </account>
          </accounts>
        </k9settings>
        """.trimIndent()
}
