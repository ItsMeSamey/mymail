package app.smallthings.email.core.ui.format

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.api.ThemeManager

internal class DefaultHtmlSettingsProvider(
    private val themeManager: ThemeManager,
) : HtmlSettingsProvider {
    override fun create(): HtmlSettings = HtmlSettings(
        useDarkMode = themeManager.appTheme == Theme.DARK,
        useFixedWidthFont = false,
    )
}
