package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.display.DefaultDisplaySettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class GeneralSettingsThemeOrderingTest : LegacyMailRobolectricTest() {
    @Test
    fun queuedAggregateSaveCannotReapplyAnOlderSelection() = runTest {
        val initial = GeneralSettings(platformConfigProvider = mock())
        val core = object : DisplayCoreSettingsPreferenceManager {
            private val state = MutableStateFlow(initial.display.coreSettings)
            override fun getConfig() = state.value
            override fun reloadImported(keys: Set<DisplayCoreSettingKey>): Unit = error("No import in this fixture")
            override fun getConfigFlow() = state
            override fun save(config: DisplayCoreSettings) { state.value = config }
        }
        val inbox: DisplayInboxSettingsPreferenceManager = section(initial.display.inboxSettings)
        val visual: DisplayVisualSettingsPreferenceManager = section(initial.display.visualSettings)
        val misc: DisplayMiscSettingsPreferenceManager = section(initial.display.miscSettings)
        val notification: NotificationPreferenceManager = section(initial.notification)
        val display = DefaultDisplaySettingsPreferenceManager(mock(), core, inbox, visual, misc)
        val editor = mock<StorageEditor>()
        val storage = mock<StorageProvider> { on { createStorageEditor() } doReturn editor }
        val manager = DefaultGeneralSettingsManager(
            storage, backgroundScope, mock(), section(initial.privacy), notification, display, core, inbox, visual,
            section(initial.display.visualSettings.messageListSettings), misc, section(initial.network),
            section(initial.debugging), section(initial.interaction), StandardTestDispatcher(testScheduler),
            initial.platformConfigProvider, mock(),
        )
        val light = initial.display.coreSettings.copy(appTheme = AppTheme.LIGHT)
        manager.save(initial.copy(display = initial.display.copy(coreSettings = light)))
        assertEquals(light, core.getConfig())

        val dark = light.copy(appTheme = AppTheme.DARK)
        core.save(dark)
        // This read precedes delivery through all asynchronously combined preference streams.
        assertEquals(dark, manager.getConfig().display.coreSettings)
        testScheduler.runCurrent()
        verify(notification).save(initial.notification)
        assertEquals(dark, core.getConfig())
        assertEquals(dark, display.getConfig().coreSettings)

        val system = dark.copy(appTheme = AppTheme.FOLLOW_SYSTEM, appLanguage = "de")
        manager.save(initial.copy(display = initial.display.copy(coreSettings = system)))
        testScheduler.runCurrent()
        assertEquals(system, manager.getConfig().display.coreSettings)
        assertEquals(system, core.getConfig())
    }

    private inline fun <T : Any, reified M : PreferenceManager<T>> section(value: T): M =
        mock {
            on { getConfig() } doReturn value
            on { getConfigFlow() } doReturn flowOf(value)
        }
}
