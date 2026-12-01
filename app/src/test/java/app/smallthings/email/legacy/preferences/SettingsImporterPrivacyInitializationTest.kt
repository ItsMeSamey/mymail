package app.smallthings.email.legacy.preferences

import app.smallthings.email.compat.legacy.di.DI.get
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import assertk.assertFailure
import assertk.assertions.isInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SettingsImporterPrivacyInitializationTest : LegacyMailRobolectricTest() {
    private val accountManager = mock<LegacyAccountManager>()
    private val generalSettingsWriter = mock<GeneralSettingsWriter>()
    private val unifiedInboxConfigurator = mock<UnifiedInboxConfigurator>()
    private val accountSettingsWriter = AccountSettingsWriter(
        accountManager = accountManager,
        importedAccountPublisher = mock(),
        localFoldersCreator = mock(),
        clock = mock(),
        generalSettingsManager = mock(),
        serverSettingsDtoSerializer = mock(),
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
        verify(unifiedInboxConfigurator, never()).configureUnifiedInbox()
    }

    private fun importer() = SettingsImporter(
        settingsFileParser = get(),
        generalSettingsValidator = get(),
        accountSettingsValidator = get(),
        generalSettingsUpgrader = get(),
        accountSettingsUpgrader = get(),
        generalSettingsWriter = generalSettingsWriter,
        accountSettingsWriter = accountSettingsWriter,
        unifiedInboxConfigurator = unifiedInboxConfigurator,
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
