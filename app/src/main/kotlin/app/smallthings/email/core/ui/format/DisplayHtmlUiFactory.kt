package app.smallthings.email.legacy.ui.helper

import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider

class DisplayHtmlUiFactory(
    private val cssClassNameProvider: CssClassNameProvider,
    private val cssStyleProviders: List<CssStyleProvider.Factory>,
    private val htmlSettingsProvider: HtmlSettingsProvider,
) {
    fun createForMessageView(): DisplayHtml = DisplayHtml(
        htmlSettings = htmlSettingsProvider.create(),
        cssClassNameProvider = cssClassNameProvider,
        cssStyleProviders = cssStyleProviders,
    )

    fun createForMessageCompose(): DisplayHtml = createForMessageView()
}
