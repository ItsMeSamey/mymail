package app.smallthings.email.legacy.ui.helper

import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.feature.mail.message.composer.html.MessageComposerHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider

class DisplayHtmlUiFactory(
    private val cssClassNameProvider: CssClassNameProvider,
    private val cssStyleProviders: List<CssStyleProvider.Factory>,
    private val messageReaderHtmlSettingsProvider: MessageReaderHtmlSettingsProvider,
    private val messageComposerHtmlSettingsProvider: MessageComposerHtmlSettingsProvider,
) {
    fun createForMessageView(): DisplayHtml = DisplayHtml(
        htmlSettings = messageReaderHtmlSettingsProvider.create(),
        cssClassNameProvider = cssClassNameProvider,
        cssStyleProviders = cssStyleProviders,
    )

    fun createForMessageCompose(): DisplayHtml = DisplayHtml(
        htmlSettings = messageComposerHtmlSettingsProvider.create(),
        cssClassNameProvider = cssClassNameProvider,
        cssStyleProviders = cssStyleProviders,
    )
}
