package app.smallthings.email.feature.mail.message.reader.impl.css

import app.smallthings.email.android.feature.mail.message.reader.api.css.DefaultCssClassNameProvider
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.GeneratedMessageCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.GlobalCssStyleProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot

internal class DefaultGlobalCssStyleProvider private constructor(
    cssClassNameProvider: CssClassNameProvider,
) : GlobalCssStyleProvider {
    override val style: String = (cssClassNameProvider as? DefaultCssClassNameProvider)?.globalStyle
        ?: MessageHtmlThemeSlot.globalStyle(cssClassNameProvider)

    internal class Factory(
        private val cssClassNameProvider: CssClassNameProvider,
    ) : GlobalCssStyleProvider.Factory {
        override fun create(htmlSettings: HtmlSettings): CssStyleProvider = DefaultGlobalCssStyleProvider(cssClassNameProvider)
    }
}

// TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
internal class LegacyGlobalCssStyleProvider(useDarkMode: Boolean) : GlobalCssStyleProvider {
    override val style: String = if (useDarkMode) MessageHtmlThemeSlot.legacyDarkStyle else ""

    internal class Factory : GlobalCssStyleProvider.Factory {
        override fun create(htmlSettings: HtmlSettings): CssStyleProvider = LegacyGlobalCssStyleProvider(
            useDarkMode = htmlSettings.useDarkMode,
        )
    }
}

internal class GeneratedMessageCss(
    cssClassNameProvider: CssClassNameProvider,
) : GeneratedMessageCssStyleProvider {

    override val style: String = (cssClassNameProvider as? DefaultCssClassNameProvider)?.generatedStyle
        ?: MessageHtmlThemeSlot.generatedStyle(cssClassNameProvider)

    class Factory(
        private val cssClassNameProvider: CssClassNameProvider,
    ) : GeneratedMessageCssStyleProvider.Factory {
        override fun create(htmlSettings: HtmlSettings) = GeneratedMessageCss(cssClassNameProvider)
    }
}
