package app.smallthings.email.legacy.preferences

import android.util.Base64
import androidx.core.net.toUri
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.account.FakeStorageBackedAccountManager
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import kotlinx.coroutines.runBlocking
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import org.jdom2.Document
import org.jdom2.input.SAXBuilder
import org.junit.Before
import org.junit.Test
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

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
