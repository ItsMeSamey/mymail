package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], qualifiers = "en")
class AppLanguageManagerTest {
    @Test
    fun frameworkLanguageChangeUpdatesResourcesAndTheNotificationLocale() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = AppLanguageManager(app, mock<SystemLocaleManager>())
        manager.init()
        assertThat(app.getString(R.string.search_action)).isEqualTo("Search")
        val qualifiers = RuntimeEnvironment.getQualifiers()
        try {
            RuntimeEnvironment.setQualifiers("fr")
            manager.onConfigurationChanged()
            assertThat(app.getString(R.string.search_action)).isEqualTo("Chercher")
            assertThat(manager.resourceLocales.value).isEqualTo(app.resources.configuration.locales)
            assertThat(manager.resourceLocales.value[0].language).isEqualTo("fr")
        } finally {
            RuntimeEnvironment.setQualifiers(qualifiers)
        }
    }

    @Test
    @Config(sdk = [36])
    fun startupAndLiveOverrideClearOnlyTheCurrentAppsLocaleAndSkipRedundantWrites() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var appLocales = LocaleList.forLanguageTags("de")
        val writes = mutableListOf<LocaleList>()
        val service = mock<LocaleManager>()
        whenever(service.applicationLocales).thenAnswer { appLocales }
        doAnswer {
            appLocales = it.getArgument(0)
            writes += appLocales
            null
        }.whenever(service).applicationLocales = org.mockito.kotlin.any()
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCALE_SERVICE) service else super.getSystemService(name)
        }
        val system = app.resources.configuration.locales
        val manager = AppLanguageManager(context, mock())
        manager.init()
        manager.onConfigurationChanged()
        assertThat(writes).isEqualTo(listOf(LocaleList.getEmptyLocaleList()))

        appLocales = LocaleList.forLanguageTags("ar")
        manager.onConfigurationChanged()
        manager.onConfigurationChanged()
        assertThat(writes).isEqualTo(List(2) { LocaleList.getEmptyLocaleList() })
        assertThat(app.resources.configuration.locales).isEqualTo(system)
    }
}
