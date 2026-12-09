package app.smallthings.email.legacy.view

import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ThemeManager

class WebViewConfigProvider(
    private val themeManager: ThemeManager,
    private val visualSettings: DisplayVisualSettingsPreferenceManager,
) {
    fun current(): WebViewConfig {
        return WebViewConfig(
            useDarkMode = themeManager.isDarkTheme,
            autoFitWidth = visualSettings.getConfig().isAutoFitWidth,
            textZoom = LegacyMail.fontSizes.messageViewContentAsPercent,
        )
    }
}
