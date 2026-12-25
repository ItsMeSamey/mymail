package app.smallthings.email.legacy.preferences

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import app.smallthings.email.compat.legacy.di.DI.get
import app.smallthings.email.core.android.account.LegacyAccountManager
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
import app.smallthings.email.legacy.storage.RobolectricTest
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.jdom2.input.SAXBuilder
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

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

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PreferencesDatabaseBootstrapTest : RobolectricTest() {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val persister = LegacyMailStoragePersister(context, TestLogger())

    @Test
    fun `fresh database creates the current empty schema directly`() {
        assertThat(persister.loadValues().getAll()).isEmpty()

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(32)
            db.rawQuery("PRAGMA table_info(preferences_storage)", null).use { cursor ->
                val columns = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
                assertThat(columns).isEqualTo(listOf("primkey", "value"))
            }
        }
    }

    @Test
    fun `current database reopens without rewriting account or OAuth values`() {
        seedDatabase(version = 32)

        repeat(2) {
            assertThat(persister.loadValues().getAll()).isEqualTo(EXISTING_VALUES)
        }
        assertDatabaseUnchanged(version = 32)
    }

    @Test
    fun `historic schema is rejected without migrating or deleting values`() {
        seedDatabase(version = 31)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 31)
    }

    @Test
    fun `newer schema is rejected without downgrading or deleting values`() {
        seedDatabase(version = 33)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 33)
    }

    @Test
    fun `unversioned existing table is not dropped during initialization`() {
        seedDatabase(version = 0)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 0)
    }

    @Test
    fun `unversioned unrelated table is preserved without adding preferences schema`() {
        assertUnversionedTablePreserved("other_table")
    }

    @Test
    fun `sqlitex table is not mistaken for a reserved sqlite underscore object`() {
        assertUnversionedTablePreserved("sqlitex")
    }

    @Test
    fun `registered corruption callback fails without deleting the database`() {
        seedDatabase(version = 32)
        var registeredHandler: DatabaseErrorHandler? = null
        val capturingContext = object : ContextWrapper(context) {
            override fun openOrCreateDatabase(
                name: String,
                mode: Int,
                factory: SQLiteDatabase.CursorFactory?,
                errorHandler: DatabaseErrorHandler?,
            ): SQLiteDatabase {
                registeredHandler = errorHandler
                return super.openOrCreateDatabase(name, mode, factory, errorHandler)
            }
        }
        LegacyMailStoragePersister(capturingContext, TestLogger()).loadValues()
        val handler = checkNotNull(registeredHandler)

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertFailsWith<SQLiteDatabaseCorruptException> { handler.onCorruption(db) }
        }

        assertDatabaseUnchanged(version = 32)
    }

    private fun assertUnversionedTablePreserved(table: String) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE $table (value TEXT)")
            db.execSQL("INSERT INTO $table (value) VALUES (?)", arrayOf("synthetic-value"))
            db.version = 0
        }

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(0)
            db.rawQuery("SELECT value FROM $table", null).use { cursor ->
                assertThat(cursor.count).isEqualTo(1)
                check(cursor.moveToFirst())
                assertThat(cursor.getString(0)).isEqualTo("synthetic-value")
            }
            db.rawQuery("SELECT name FROM sqlite_master WHERE name = 'preferences_storage'", null).use { cursor ->
                assertThat(cursor.count).isEqualTo(0)
            }
        }
    }

    private fun seedDatabase(version: Int) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                "CREATE TABLE preferences_storage (primkey TEXT PRIMARY KEY ON CONFLICT REPLACE, value TEXT)",
            )
            EXISTING_VALUES.forEach { (key, value) ->
                db.execSQL("INSERT INTO preferences_storage (primkey, value) VALUES (?, ?)", arrayOf(key, value))
            }
            db.version = version
        }
    }

    private fun assertDatabaseUnchanged(version: Int) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(version)
            db.rawQuery("SELECT primkey, value FROM preferences_storage", null).use { cursor ->
                val values = buildMap {
                    while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
                }
                assertThat(values).isEqualTo(EXISTING_VALUES)
            }
        }
    }

    companion object {
        private const val DATABASE_NAME = "preferences_storage"
        private val EXISTING_VALUES = mapOf(
            "accountUuids" to "synthetic-account",
            "synthetic-account.oAuthState" to "synthetic-authorization-state",
            "synthetic-account.clientIdPresetKey" to "thunderbird_desktop",
            "animations" to "false",
        )
    }
}

class SettingsImporterPrivacyInitializationTest : LegacyMailRobolectricTest() {
    private val accountManager = mock<LegacyAccountManager>()
    private val generalSettingsWriter = mock<GeneralSettingsWriter>()
    private val accountSettingsWriter = AccountSettingsWriter(
        accountManager = accountManager,
        importedAccountPublisher = mock(),
        localFoldersCreator = mock(),
        clock = mock(),
        avatarImageRepository = mock(),
        context = mock(),
    )

    @Test
    fun `existing accounts are initialized before global settings are written`() = runTest {
        whenever(accountManager.findAll()).thenReturn(emptyList())
        whenever(generalSettingsWriter.write(any())).thenReturn(true)

        importer().importSettings(globalSettingsInput(), globalSettings = true, accountUuids = emptyList())

        inOrder(accountManager, generalSettingsWriter) {
            verify(accountManager).findAll()
            verify(generalSettingsWriter).write(any())
        }
    }

    @Test
    fun `failed privacy initialization aborts import before any global write`() = runTest {
        whenever(accountManager.findAll()).thenThrow(IllegalStateException("Synthetic storage failure"))

        assertFailure {
            importer().importSettings(globalSettingsInput(), globalSettings = true, accountUuids = emptyList())
        }.isInstanceOf<SettingsImportExportException>()

        verify(generalSettingsWriter, never()).write(any())
    }

    private fun importer() = SettingsImporter(
        settingsFileParser = get(),
        generalSettingsValidator = get(),
        accountSettingsValidator = get(),
        generalSettingsUpgrader = get(),
        accountSettingsUpgrader = get(),
        generalSettingsWriter = generalSettingsWriter,
        accountSettingsWriter = accountSettingsWriter,
    )

    private fun globalSettingsInput() = """
        <k9settings format="1" version="114">
          <global>
            <value key="hideUserAgent">false</value>
            <value key="hideTimeZone">false</value>
            <value key="client_id_preset_key">email_mobile</value>
          </global>
        </k9settings>
    """.trimIndent().byteInputStream()
}
