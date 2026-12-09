package app.smallthings.email.core.ui.format

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.android.feature.mail.message.reader.api.css.DefaultCssClassNameProvider
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.api.ThemeManager
import app.smallthings.email.feature.mail.message.reader.api.css.GlobalCssStyleProvider
import app.smallthings.email.legacy.ui.helper.DisplayHtmlUiFactory
import org.junit.Test

class DefaultHtmlSettingsProviderTest {
    @Test
    fun `dark application supplies dark HTML`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.DARK),
        )

        val result = testSubject.create()

        assertThat(result.useDarkMode).isEqualTo(true)
    }

    @Test
    fun `light application supplies light HTML`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.LIGHT),
        )

        assertThat(testSubject.create().useDarkMode).isEqualTo(false)
    }

    @Test
    fun `existing factory uses current application theme for reader and composer documents`() {
        val themes = FakeThemeManager(appTheme = Theme.LIGHT)
        val applied = mutableListOf<HtmlSettings>()
        val css = GlobalCssStyleProvider.Factory { settings ->
            applied.add(settings)
            object : GlobalCssStyleProvider { override val style = "" }
        }
        val testSubject = DisplayHtmlUiFactory(
            cssClassNameProvider = DefaultCssClassNameProvider(FeatureFlagProvider { FeatureFlagResult.Disabled }, "test"),
            cssStyleProviders = listOf(css),
            htmlSettingsProvider = DefaultHtmlSettingsProvider(themes),
        )
        testSubject.createForMessageView().wrapMessageContent("Reader")
        testSubject.createForMessageCompose().wrapMessageContent("Composer")

        themes.appTheme = Theme.DARK

        testSubject.createForMessageView().wrapMessageContent("Reader")
        testSubject.createForMessageCompose().wrapMessageContent("Composer")
        val light = HtmlSettings(useDarkMode = false)
        val dark = HtmlSettings(useDarkMode = true)
        assertThat(applied.toList()).isEqualTo(listOf(light, light, dark, dark))
    }
}

private class FakeThemeManager(
    override var appTheme: Theme,
) : ThemeManager {
    override val appThemeResourceId: Int = 0
    override val dialogThemeResourceId: Int = 0
    override val translucentDialogThemeResourceId: Int = 0
}
