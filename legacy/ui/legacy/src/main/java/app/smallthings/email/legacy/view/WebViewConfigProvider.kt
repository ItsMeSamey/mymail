package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.theme.api.Theme
import app.smallthings.email.core.ui.theme.manager.ThemeManager

class WebViewConfigProvider(
    private val themeManager: ThemeManager,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun createForMessageView() = createWebViewConfig(themeManager.appTheme)

    fun createForMessageCompose() = createWebViewConfig(themeManager.appTheme)

    private fun createWebViewConfig(theme: Theme): WebViewConfig {
        return WebViewConfig(
            useDarkMode = theme == Theme.DARK,
            autoFitWidth = generalSettingsManager.getConfig().display.visualSettings.isAutoFitWidth,
            textZoom = LegacyMail.fontSizes.messageViewContentAsPercent,
        )
    }
}
