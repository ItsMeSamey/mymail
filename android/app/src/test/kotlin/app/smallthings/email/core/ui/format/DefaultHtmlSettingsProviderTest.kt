package app.smallthings.email.core.ui.format

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.android.feature.mail.message.reader.api.css.DefaultCssClassNameProvider
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.api.ThemeManager
import app.smallthings.email.feature.mail.message.reader.api.css.GlobalCssStyleProvider
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.message.html.htmlModule
import app.smallthings.email.legacy.ui.uiModule
import app.smallthings.email.core.common.inject.factoryListOf
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.junit.Test

class DefaultHtmlSettingsProviderTest {
    @Test
    fun `dark application supplies dark HTML`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(isDarkTheme = true),
        )

        val result = testSubject.create()

        assertThat(result.useDarkMode).isEqualTo(true)
    }

    @Test
    fun `light application supplies light HTML`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(isDarkTheme = false),
        )

        assertThat(testSubject.create().useDarkMode).isEqualTo(false)
    }

    @Test
    fun `existing factory uses current application theme for reader and composer documents`() {
        val themes = FakeThemeManager(isDarkTheme = false)
        val applied = mutableListOf<HtmlSettings>()
        val css = GlobalCssStyleProvider.Factory { settings ->
            applied.add(settings)
            object : GlobalCssStyleProvider { override val style = "" }
        }
        val graph = koinApplication {
            modules(htmlModule, uiModule, module {
                single<ThemeManager> { themes }
                single<CssClassNameProvider> {
                    DefaultCssClassNameProvider(FeatureFlagProvider { FeatureFlagResult.Disabled }, "test")
                }
                factoryListOf<CssStyleProvider.Factory>({ css })
            })
        }
        try {
            val first = graph.koin.get<DisplayHtml>()
            first.wrapMessageContent("Reader")
            graph.koin.get<DisplayHtml>().wrapMessageContent("Composer")
            themes.isDarkTheme = true
            graph.koin.get<DisplayHtml>().wrapMessageContent("Reader")
            graph.koin.get<DisplayHtml>().wrapMessageContent("Signature")
            first.wrapMessageContent("Already open")
            val light = HtmlSettings(useDarkMode = false)
            val dark = HtmlSettings(useDarkMode = true)
            assertThat(applied.toList()).isEqualTo(listOf(light, light, dark, dark, light))
        } finally {
            graph.close()
        }
    }
}

private class FakeThemeManager(
    override var isDarkTheme: Boolean,
) : ThemeManager {
    override val appThemeResourceId: Int = 0
    override val dialogThemeResourceId: Int = 0
    override val translucentDialogThemeResourceId: Int = 0
}
