package app.smallthings.email.legacy.message.html

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider

class DisplayHtmlFactory(
    private val cssClassNameProvider: CssClassNameProvider,
    private val cssStyleProviders: List<CssStyleProvider.Factory>,
) {
    fun create(settings: HtmlSettings): DisplayHtml = DisplayHtml(
        htmlSettings = settings,
        cssClassNameProvider = cssClassNameProvider,
        cssStyleProviders = cssStyleProviders,
    )
}
