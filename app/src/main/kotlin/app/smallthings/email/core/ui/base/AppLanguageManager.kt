package app.smallthings.email.legacy.ui.base

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleChangeListener
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppLanguageManager(
    private val context: Context,
    private val systemLocaleManager: SystemLocaleManager,
) {
    private val locales = MutableStateFlow(context.resources.configuration.locales)
    val resourceLocales = locales.asStateFlow()
    private val systemLocaleListener = SystemLocaleChangeListener(::onConfigurationChanged)

    fun init() {
        onConfigurationChanged()
        systemLocaleManager.addListener(systemLocaleListener)
    }

    fun onConfigurationChanged() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = checkNotNull(context.getSystemService(LocaleManager::class.java))
            if (!manager.applicationLocales.isEmpty) manager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
        locales.value = context.resources.configuration.locales
    }
}
