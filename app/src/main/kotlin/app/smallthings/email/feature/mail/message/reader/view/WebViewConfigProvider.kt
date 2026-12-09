package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager

class WebViewConfigProvider(
    private val themeManager: ThemeManager,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun createForMessageView() = createWebViewConfig()

    fun createForMessageCompose() = createWebViewConfig()

    private fun createWebViewConfig(): WebViewConfig {
        return WebViewConfig(
            useDarkMode = themeManager.isDarkTheme,
            autoFitWidth = generalSettingsManager.getConfig().display.visualSettings.isAutoFitWidth,
            textZoom = LegacyMail.fontSizes.messageViewContentAsPercent,
        )
    }
}
