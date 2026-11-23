package app.smallthings.email.legacy.preferences

import app.smallthings.email.compat.legacy.di.DI.get
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.privacy.PrivacySettingsPreferenceManager
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.storage.legacy.AccountStorageHandler
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.account.FakeStorageBackedAccountManager
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.jdom2.input.SAXBuilder
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class InteractionSettingsBackupTest : LegacyMailRobolectricTest() {
    @Before
    fun setUp() {
        loadKoinModules(
            module {
                single<LegacyAccountManager> {
                    FakeStorageBackedAccountManager(
                        storageProvider = get<StorageProvider>(),
                        accountStorageHandler = get<AccountStorageHandler>(),
                        accountDefaultsProvider = get<AccountDefaultsProvider>(),
                    )
                }
            },
        )
    }

    @Test
    fun `nondefault interaction choices round trip through XML into an empty destination`() = runTest {
        val source = mock<StorageProvider>()
        whenever(source.storage).thenReturn(
            InMemoryStorage(nondefaults + ("unlisted.synthetic.secret" to "not-exportable"), mock()),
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
        nondefaults.forEach { (key, value) -> assertThat(exported[key]).isEqualTo(value) }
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
    fun `pre-fork backup without interaction fields preserves current choices`() = runTest {
        seedNondefaults()

        val result = importer().importSettings(backup(version = 114), globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `previous fork backup without interaction fields preserves current choices`() = runTest {
        seedNondefaults()

        val result = importer().importSettings(backup(version = 115), globalSettings = true, accountUuids = emptyList())

        assertThat(result.globalSettings).isTrue()
        assertNondefaults()
    }

    @Test
    fun `current partial backup without interaction fields preserves current choices`() = runTest {
        seedNondefaults()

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
    }

    private fun assertNondefaults() {
        val stored = get<StorageProvider>().storage.getAll()
        nondefaults.forEach { (key, value) -> assertThat(stored[key]).isEqualTo(value) }
        val privacy = get<PrivacySettingsPreferenceManager>().getConfig()
        val notifications = get<NotificationPreferenceManager>().getConfig()
        assertThat(privacy.isIncognitoKeyboardEnabled).isTrue()
        assertThat(notifications.messageActionsOrder).isEqualTo(nondefaults.getValue("messageActionsOrder").split(','))
        assertThat(notifications.messageActionsCutoff).isEqualTo(1)
    }

    private fun importer() = SettingsImporter(
        settingsFileParser = get(),
        generalSettingsValidator = get(),
        accountSettingsValidator = get(),
        generalSettingsUpgrader = get(),
        accountSettingsWriter = get(),
        accountSettingsUpgrader = get(),
        generalSettingsWriter = get(),
        unifiedInboxConfigurator = mock(),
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
        "incognitoKeyboard" to "true",
        "messageActionsOrder" to "spam,archive,star,delete,mark_as_read,reply",
        "messageActionsCutoff" to "1",
    )
}
