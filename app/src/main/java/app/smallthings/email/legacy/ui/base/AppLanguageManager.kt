package app.smallthings.email.legacy.ui.base

import android.content.res.Resources
import app.smallthings.email.legacy.ui.base.extensions.currentLocale
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleChangeListener
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.update

/**
 * Manages app language changes.
 *
 * - Sets the default locale when the app language is changed.
 * - Notifies listeners when the app language has changed.
 */
class AppLanguageManager(
    private val systemLocaleManager: SystemLocaleManager,
    private val coroutineScope: CoroutineScope = MainScope(),
    private val displayCoreSettingsPreferenceManager: DisplayCoreSettingsPreferenceManager,
) {
    private var currentOverrideLocale: Locale? = null
    private var appliedLanguage: String? = null
    private var languageUpdates: Job? = null
    private val _overrideLocale = MutableSharedFlow<Locale?>(replay = 1)
    private val _appLocale = MutableSharedFlow<Locale>(replay = 1)
    val overrideLocale: Flow<Locale?> = _overrideLocale
    val appLocale: Flow<Locale> = _appLocale

    private val systemLocaleListener = SystemLocaleChangeListener {
        coroutineScope.launch {
            _appLocale.emit(systemLocale)
        }
    }

    fun init() {
        applyConfiguredLanguage()
        if (languageUpdates == null) {
            languageUpdates = coroutineScope.launch {
                displayCoreSettingsPreferenceManager.getConfigFlow()
                    .map { it.appLanguage }
                    .distinctUntilChanged()
                    .collect { applyConfiguredLanguage() }
            }
        }
    }

    fun getOverrideLocale(): Locale? = currentOverrideLocale

    fun getAppLanguage(): String {
        return displayCoreSettingsPreferenceManager.getConfig().appLanguage
    }

    fun setAppLanguage(appLanguage: String) {
        if (appLanguage != getAppLanguage()) {
            displayCoreSettingsPreferenceManager.update { displayCoreSettings ->
                displayCoreSettings.copy(appLanguage = appLanguage)
            }
        }
        applyConfiguredLanguage()
    }

    private fun applyConfiguredLanguage() {
        val appLanguage = getAppLanguage()
        if (appLanguage == appliedLanguage) return

        setLocale(appLanguage)
        appliedLanguage = appLanguage
    }

    fun applyOverrideLocale() {
        currentOverrideLocale?.let { overrideLocale ->
            Locale.setDefault(overrideLocale)
        }
    }

    private fun setLocale(appLanguage: String) {
        val overrideLocale = getOverrideLocaleForLanguage(appLanguage)
        currentOverrideLocale = overrideLocale

        val locale = overrideLocale ?: systemLocale
        Locale.setDefault(locale)

        if (overrideLocale == null) {
            systemLocaleManager.addListener(systemLocaleListener)
        } else {
            systemLocaleManager.removeListener(systemLocaleListener)
        }

        coroutineScope.launch {
            _overrideLocale.emit(overrideLocale)
            _appLocale.emit(locale)
        }
    }

    private fun getOverrideLocaleForLanguage(appLanguage: String): Locale? {
        return if (appLanguage.isEmpty()) {
            null
        } else if (appLanguage.length == 5 && appLanguage[2] == '_') {
            // language is in the form: en_US
            val language = appLanguage.substring(0, 2)
            val country = appLanguage.substring(3)
            Locale.Builder()
                .setLanguage(language)
                .setRegion(country)
                .build()
        } else {
            Locale.Builder()
                .setLanguage(appLanguage)
                .build()
        }
    }

    private val systemLocale get() = Resources.getSystem().configuration.currentLocale
}
