package app.smallthings.email.feature.mail.message.reader.impl.html

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.api.ThemeManager
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider

internal class DefaultMessageReaderHtmlSettingsProvider(
    private val themeManager: ThemeManager,
    private val visualSettingsPreferenceManager: DisplayVisualSettingsPreferenceManager,
) : MessageReaderHtmlSettingsProvider {
    override fun create(): HtmlSettings = HtmlSettings(
        useDarkMode = themeManager.appTheme == Theme.DARK,
        useFixedWidthFont = visualSettingsPreferenceManager.getConfig().isUseMessageViewFixedWidthFont,
    )
}
