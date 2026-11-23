package app.smallthings.email.feature.mail.message.composer.internal.html

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.api.ThemeManager
import app.smallthings.email.feature.mail.message.composer.html.MessageComposerHtmlSettingsProvider

internal class DefaultMessageComposerHtmlSettingsProvider(
    private val themeManager: ThemeManager,
) : MessageComposerHtmlSettingsProvider {
    override fun create(): HtmlSettings = HtmlSettings(
        useDarkMode = themeManager.appTheme == Theme.DARK,
        useFixedWidthFont = false,
    )
}
