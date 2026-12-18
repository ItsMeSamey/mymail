package app.smallthings.email.legacy.preferences

import app.smallthings.email.compat.legacy.di.DI.get
import app.smallthings.email.core.preference.PreferenceChangePublisher
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.interaction.ReaderReplyForwardMode
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.privacy.PrivacySettingsPreferenceManager
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.account.storageBackedImportAccountModule
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.jdom2.input.SAXBuilder
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class InteractionSettingsBackupTest : LegacyMailRobolectricTest() {
    @Before
    fun setUp() {
        loadKoinModules(storageBackedImportAccountModule)
    }

    @Test
    fun `nondefault interaction choices round trip through XML into an empty destination`() = runTest {
        val source = mock<StorageProvider>()
        whenever(source.storage).thenReturn(
            InMemoryStorage(
                nondefaults + mapOf(
                    "messageViewPostMarkAsUnreadAction" to PostMarkAsUnreadNavigation.ReturnToMessageList.name,
                    "threadedView" to "true",
                    "useBackgroundAsUnreadIndicator" to "false",
                    "isUseBackgroundAsUnreadIndicator" to "false",
                    "useVolumeKeysForNavigation" to "true",
                    "unlisted.synthetic.secret" to "not-exportable",
                ),
                mock(),
            ),
        )
        val exporter = SettingsExporter(
            contentResolver = RuntimeEnvironment.getApplication().contentResolver,
            accountManager = get(),
            storageProvider = source,
            folderSettingsProvider = get(),
            folderQueryRepository = get(),
            notificationSettingsUpdater = mock(),
            filePrefixProvider = mock(),
        )
        val bytes = ByteArrayOutputStream().use { output ->
            exporter.exportPreferences(output, includeGlobals = true, accountUuids = emptySet(), includePasswords = false)
            output.toByteArray()
        }
        val document = SAXBuilder().build(bytes.inputStream())
        val exported = document.rootElement.getChild("global").getChildren("value")
            .associate { it.getAttributeValue("key") to it.text }
        assertThat(document.rootElement.name).isEqualTo("k9settings")
        assertThat(document.rootElement.getAttributeValue("format")).isEqualTo("1")
        assertThat(document.rootElement.getAttributeValue("version")).isEqualTo(Settings.VERSION.toString())
        val aliasedKeys = mapOf(
            "messageViewPostMarkAsReadAction" to "messageViewPostMarkAsUnreadAction",
            "isThreadedViewEnabled" to "threadedView",
            "isUseBackgroundAsUnreadIndicator" to "useBackgroundAsUnreadIndicator",
        )
        nondefaults.forEach { (key, value) ->
            assertThat(exported[aliasedKeys[key] ?: key]).isEqualTo(value)
        }
        aliasedKeys.keys.forEach { assertThat(exported[it]).isNull() }
        assertThat(exported["useBackgroundAsUnreadIndicator"]).isEqualTo("true")
        assertThat(exported["useVolumeKeysForNavigation"]).isEqualTo("false")
        assertThat(exported["unlisted.synthetic.secret"]).isNull()

        // The source is a separate snapshot; erase only this isolated Robolectric destination.
        val destination = get<StorageProvider>()
        val editor = destination.createStorageEditor()
        destination.storage.getAll().keys.forEach(editor::remove)
        assertThat(editor.commit()).isTrue()
        assertThat(destination.storage.getAll()).isEmpty()

        val result = importer().importSettings(bytes.inputStream(), globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `explicit backup choices update existing reader and message-list preferences`() = runTest {
        seedNondefaults()
        val interaction = get<InteractionSettingsPreferenceManager>()
        val inbox = get<DisplayInboxSettingsPreferenceManager>()
        val provider = get<StorageProvider>()
        assertThat(provider.createStorageEditor().putBoolean("isUseBackgroundAsUnreadIndicator", false).commit()).isTrue()
        assertThat(inbox.getConfig().isThreadedViewEnabled).isFalse()
        assertThat(interaction.getConfig().messageViewPostMarkAsUnreadNavigation)
            .isEqualTo(PostMarkAsUnreadNavigation.StayOnCurrentMessage)
        val input = backup(
            Settings.VERSION,
            """
            <value key="messageViewPostMarkAsUnreadAction">ReturnToMessageList</value>
            <value key="readerReplyForwardMode">Menu</value>
            <value key="threadedView">true</value>
            <value key="useBackgroundAsUnreadIndicator">false</value>
            <value key="useVolumeKeysForNavigation">true</value>
            """.trimIndent(),
        )

        val result = importer().importSettings(input, globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        val stored = get<StorageProvider>().storage
        assertThat(stored.getString("messageViewPostMarkAsReadAction"))
            .isEqualTo(PostMarkAsUnreadNavigation.ReturnToMessageList.name)
        assertThat(stored.getStringOrNull("messageViewPostMarkAsUnreadAction")).isNull()
        assertThat(stored.getString("readerReplyForwardMode")).isEqualTo(ReaderReplyForwardMode.Menu.name)
        assertThat(stored.getBoolean("isThreadedViewEnabled", false)).isTrue()
        assertThat(stored.getStringOrNull("threadedView")).isNull()
        assertThat(stored.getString("isUseBackgroundAsUnreadIndicator")).isEqualTo("true")
        assertThat(stored.getStringOrNull("useBackgroundAsUnreadIndicator")).isNull()
        assertThat(stored.getString("useVolumeKeysForNavigation")).isEqualTo("false")
        assertThat(inbox.getConfig().isThreadedViewEnabled).isTrue()
        assertThat(interaction.getConfig().messageViewPostMarkAsUnreadNavigation)
            .isEqualTo(PostMarkAsUnreadNavigation.ReturnToMessageList)
        assertThat(interaction.getConfig().readerReplyForwardMode).isEqualTo(ReaderReplyForwardMode.Menu)
    }

    @Test
    fun `version 23 reader theme migrates from app theme type to reader theme type`() {
        for ((legacyReaderTheme, expected) in listOf("dark" to "USE_GLOBAL", "light" to "LIGHT")) {
            val validated = get<GeneralSettingsValidator>().validate(
                contentVersion = 23,
                settings = mapOf(
                    "theme" to "dark",
                    "messageViewTheme" to legacyReaderTheme,
                    "fontSizeMessageViewContent" to "normal",
                ),
            )
            val upgraded = get<GeneralSettingsUpgrader>().upgrade(23, validated)

            assertThat(GeneralSettingsDescriptions.convert(upgraded)["messageViewTheme"]).isEqualTo(expected)
        }
    }

    @Test
    fun `version one backup preserves choices introduced by later schemas`() = runTest {
        seedNondefaults()
        assertNondefaults()
        val input = backup(
            version = 1,
            extra = """<value key="fontSizeMessageViewContent">largest</value>""",
        )

        val result = importer().importSettings(input, globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertThat(get<StorageProvider>().storage.getInt("fontSizeMessageViewContentPercent", -1)).isEqualTo(250)
        assertNondefaults()
    }

    @Test
    fun `version one omitting the font preserves the current percentage and imports other settings`() = runTest {
        val storageProvider = get<StorageProvider>()
        val previousFontPercent = LegacyMail.fontSizes.messageViewContentAsPercent
        try {
            val editor = storageProvider.createStorageEditor()
            editor.putInt("fontSizeMessageViewContentPercent", 175)
            editor.putBoolean("confirmDelete", true)
            assertThat(editor.commit()).isTrue()

            val result = importer().importSettings(backup(version = 1), globalSettings = true, accountUuids = emptyList())

            assertThat(result.globalSettings).isTrue()
            assertThat(storageProvider.storage.getBoolean("confirmDelete", true)).isFalse()
            assertThat(storageProvider.storage.getInt("fontSizeMessageViewContentPercent", -1)).isEqualTo(175)
            assertThat(LegacyMail.fontSizes.messageViewContentAsPercent).isEqualTo(175)
        } finally {
            LegacyMail.fontSizes.messageViewContentAsPercent = previousFontPercent
        }
    }

    @Test
    fun `pre-fork backup without interaction fields preserves current choices`() = runTest {
        seedNondefaults()

        val result = importer().importSettings(backup(version = 114), globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `older fork backups without interaction fields preserve current choices`() = runTest {
        seedNondefaults()

        for (version in listOf(115, 117)) {
            val result = importer().importSettings(backup(version), globalSettings = true, accountUuids = emptyList())

            assertThat(result.globalSettings).isTrue()
            assertNondefaults()
        }
    }

    @Test
    fun `current partial backup without interaction fields preserves current choices`() = runTest {
        seedNondefaults()
        assertNondefaults()

        val result = importer().importSettings(backup(Settings.VERSION), globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `invalid interaction values cannot replace destination choices`() = runTest {
        seedNondefaults()
        val input = backup(
            Settings.VERSION,
            """
              <value key="incognitoKeyboard">yes</value>
              <value key="messageActionsOrder">delete,delete</value>
              <value key="messageActionsCutoff">-1</value>
              <value key="messageViewPostMarkAsUnreadAction">invalid</value>
              <value key="readerReplyForwardMode">invalid</value>
              <value key="threadedView">invalid</value>
              <value key="useBackgroundAsUnreadIndicator">invalid</value>
            """.trimIndent(),
        )

        val result = importer().importSettings(input, globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `notification action validators reject unknown blank duplicate and out of range values`() {
        for (order in listOf("unknown", "", "reply,", "reply,reply")) {
            assertThat(GeneralSettingsDescriptions.validate(Settings.VERSION, mapOf("messageActionsOrder" to order))).isEmpty()
        }
        for (cutoff in listOf("-1", "4", "not-a-number")) {
            assertThat(GeneralSettingsDescriptions.validate(Settings.VERSION, mapOf("messageActionsCutoff" to cutoff))).isEmpty()
        }
        for (cutoff in listOf("0", "3")) {
            val validated = GeneralSettingsDescriptions.validate(Settings.VERSION, mapOf("messageActionsCutoff" to cutoff))
            assertThat(validated["messageActionsCutoff"]).isEqualTo(cutoff.toInt())
        }
    }

    private fun seedNondefaults() {
        val editor = get<StorageProvider>().createStorageEditor()
        nondefaults.forEach { (key, value) -> editor.putString(key, value) }
        assertThat(editor.commit()).isTrue()
        get<PreferenceChangePublisher>().publish(PreferenceScope.INTERACTION)
        get<PreferenceChangePublisher>().publish(PreferenceScope.DISPLAY_INBOX)
        get<PreferenceChangePublisher>().publish(PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST)
        get<PreferenceChangePublisher>().publish(PreferenceScope.PRIVACY)
        get<PreferenceChangePublisher>().publish(PreferenceScope.NOTIFICATION)
    }

    private fun assertNondefaults() {
        val stored = get<StorageProvider>().storage.getAll()
        nondefaults.forEach { (key, value) -> assertThat(stored[key]).isEqualTo(value) }
        val inbox = get<DisplayInboxSettingsPreferenceManager>().getConfig()
        assertThat(inbox.isThreadedViewEnabled).isFalse()
        val interaction = get<InteractionSettingsPreferenceManager>().getConfig()
        assertThat(interaction.messageViewPostMarkAsUnreadNavigation)
            .isEqualTo(PostMarkAsUnreadNavigation.StayOnCurrentMessage)
        assertThat(interaction.readerReplyForwardMode).isEqualTo(ReaderReplyForwardMode.Menu)
        val privacy = get<PrivacySettingsPreferenceManager>().getConfig()
        val notifications = get<NotificationPreferenceManager>().getConfig()
        assertThat(privacy.isIncognitoKeyboardEnabled).isTrue()
        assertThat(notifications.messageActionsOrder).isEqualTo(nondefaults.getValue("messageActionsOrder").split(','))
        assertThat(notifications.messageActionsCutoff).isEqualTo(1)
    }

    @Test
    fun `older backup and invalid capacity preserve disabled rendered cache`() = runTest {
        val stored = get<StorageProvider>()
        val key = "renderedMessageCacheSizeMiB"
        assertThat(stored.createStorageEditor().putInt(key, 0).commit()).isTrue()
        for (input in listOf(backup(118), backup(Settings.VERSION, """<value key="$key">511</value>"""))) {
            assertThat(importer().importSettings(input, globalSettings = true, accountUuids = emptyList()).globalSettings).isTrue()
            assertThat(stored.storage.getInt(key, -1)).isEqualTo(0)
        }
        val input = backup(Settings.VERSION, """<value key="$key">1024</value>""")
        assertThat(importer().importSettings(input, globalSettings = true, accountUuids = emptyList()).globalSettings).isTrue()
        assertThat(stored.storage.getInt(key, -1)).isEqualTo(1024)
    }

    private fun importer() = SettingsImporter(
        settingsFileParser = get(),
        generalSettingsValidator = get(),
        accountSettingsValidator = get(),
        generalSettingsUpgrader = get(),
        accountSettingsWriter = get(),
        accountSettingsUpgrader = get(),
        generalSettingsWriter = get(),
    )

    private fun backup(version: Int, extra: String = "") = """
        <k9settings format="1" version="$version">
          <global>
            <value key="confirmDelete">false</value>
            $extra
          </global>
        </k9settings>
    """.trimIndent().byteInputStream()

    private val nondefaults = mapOf(
        "renderedMessageCacheSizeMiB" to "0",
        "incognitoKeyboard" to "true",
        "splitViewMode" to "WHEN_UNFOLDED",
        "messageActionsOrder" to "spam,archive,star,delete,mark_as_read,reply",
        "messageActionsCutoff" to "1",
        "messageViewPostMarkAsReadAction" to PostMarkAsUnreadNavigation.StayOnCurrentMessage.name,
        "readerReplyForwardMode" to ReaderReplyForwardMode.TapPrimaryHoldAlternate.name,
        "isThreadedViewEnabled" to "false",
    )
}
