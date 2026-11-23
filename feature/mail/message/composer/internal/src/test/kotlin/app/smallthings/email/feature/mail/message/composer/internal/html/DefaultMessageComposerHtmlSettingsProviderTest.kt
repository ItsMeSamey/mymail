package app.smallthings.email.feature.mail.message.composer.internal.html

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.api.ThemeManager
import org.junit.Test

class DefaultMessageComposerHtmlSettingsProviderTest {
    @Test
    fun `dark application overrides an old light composer preference`() {
        val testSubject = DefaultMessageComposerHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.DARK, messageComposeTheme = Theme.LIGHT),
        )

        val result = testSubject.create()

        assertThat(result.useDarkMode).isEqualTo(true)
        assertThat(result.useFixedWidthFont).isEqualTo(false)
    }

    @Test
    fun `light application overrides an old dark composer preference`() {
        val testSubject = DefaultMessageComposerHtmlSettingsProvider(
            FakeThemeManager(appTheme = Theme.LIGHT, messageComposeTheme = Theme.DARK),
        )

        assertThat(testSubject.create().useDarkMode).isEqualTo(false)
    }

    @Test
    fun `existing provider reads the current application theme on each render`() {
        val themes = FakeThemeManager(appTheme = Theme.LIGHT, messageComposeTheme = Theme.LIGHT)
        val testSubject = DefaultMessageComposerHtmlSettingsProvider(themes)
        assertThat(testSubject.create().useDarkMode).isEqualTo(false)

        themes.appTheme = Theme.DARK

        assertThat(testSubject.create().useDarkMode).isEqualTo(true)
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
