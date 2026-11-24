package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.res.Resources
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.base.extensions.currentLocale
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AppLanguageManagerTest {
    @Test
    fun importedLanguageUpdatesLocaleWithoutReapplyingForUnrelatedSettings() = runTest {
        val original = Locale.getDefault()
        try {
            val preferences = TestDisplaySettings(appLanguage = "en")
            val manager = AppLanguageManager(mock(), backgroundScope, preferences)
            val overrides = mutableListOf<Locale?>()
            val effectiveLocales = mutableListOf<Locale>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                manager.overrideLocale.collect { overrides.add(it) }
            }
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                manager.appLocale.collect { effectiveLocales.add(it) }
            }

            manager.init()
            runCurrent()
            assertEquals(Locale.ENGLISH, manager.getOverrideLocale())

            preferences.publishImportedLanguage("fr")
            runCurrent()
            assertEquals(Locale.FRENCH, manager.getOverrideLocale())
            assertEquals(Locale.FRENCH, Locale.getDefault())

            preferences.save(preferences.getConfig().copy(fixedMessageViewTheme = false))
            manager.init()
            runCurrent()
            assertEquals(listOf(Locale.ENGLISH, Locale.FRENCH), overrides)
            assertEquals(listOf(Locale.ENGLISH, Locale.FRENCH), effectiveLocales)
            assertEquals(1, preferences.saveCount)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun directSelectionAppliesImmediatelyAndImportedFollowDeviceClearsOverride() = runTest {
        val original = Locale.getDefault()
        try {
            val preferences = TestDisplaySettings(appLanguage = "en")
            val systemLocaleManager = mock<SystemLocaleManager>()
            val manager = AppLanguageManager(systemLocaleManager, backgroundScope, preferences)
            val overrides = mutableListOf<Locale?>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                manager.overrideLocale.collect { overrides.add(it) }
            }

            manager.init()
            runCurrent()
            manager.setAppLanguage("fr")
            assertEquals(Locale.FRENCH, manager.getOverrideLocale())
            assertEquals(Locale.FRENCH, Locale.getDefault())
            runCurrent()
            assertEquals(listOf(Locale.ENGLISH, Locale.FRENCH), overrides)

            preferences.publishImportedLanguage("")
            runCurrent()
            assertNull(manager.getOverrideLocale())
            assertEquals(Resources.getSystem().configuration.currentLocale, Locale.getDefault())
            assertEquals(listOf(Locale.ENGLISH, Locale.FRENCH, null), overrides)
            verify(systemLocaleManager).addListener(org.mockito.kotlin.any())
        } finally {
            Locale.setDefault(original)
        }
    }

    private class TestDisplaySettings(appLanguage: String) : DisplayCoreSettingsPreferenceManager {
        private val state = MutableStateFlow(DisplayCoreSettings(appLanguage = appLanguage))
        var saveCount = 0
            private set

        override fun getConfig() = state.value
        override fun getConfigFlow() = state

        override fun save(config: DisplayCoreSettings) {
            saveCount++
            state.value = config
        }

        override fun reloadImported(keys: Set<DisplayCoreSettingKey>) = Unit

        fun publishImportedLanguage(language: String) {
            state.value = state.value.copy(appLanguage = language)
        }
    }
}
