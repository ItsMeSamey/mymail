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
    fun `dark application overrides an old light composer preference`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.DARK, messageComposeTheme = Theme.LIGHT),
        )

        val result = testSubject.create()

        assertThat(result.useDarkMode).isEqualTo(true)
        assertThat(result.useFixedWidthFont).isEqualTo(false)
    }

    @Test
    fun `light application overrides an old dark composer preference`() {
        val testSubject = DefaultHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.LIGHT, messageComposeTheme = Theme.DARK),
        )

        assertThat(testSubject.create().useDarkMode).isEqualTo(false)
    }

    @Test
    fun `existing factory uses current application theme for reader and composer documents`() {
        val themes = FakeThemeManager(appTheme = Theme.LIGHT, messageComposeTheme = Theme.LIGHT)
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
        val light = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
        val dark = HtmlSettings(useDarkMode = true, useFixedWidthFont = false)
        assertThat(applied.toList()).isEqualTo(listOf(light, light, dark, dark))
    }
}

private class FakeThemeManager(
    override var appTheme: Theme,
    override val messageComposeTheme: Theme,
) : ThemeManager {
    override val messageViewTheme: Theme = Theme.LIGHT
    override val appThemeResourceId: Int = 0
    override val messageViewThemeResourceId: Int = 0
    override val messageComposeThemeResourceId: Int = 0
    override val dialogThemeResourceId: Int = 0
    override val translucentDialogThemeResourceId: Int = 0
}
