package app.smallthings.email.feature.mail.message.reader.impl.css

import app.smallthings.email.android.feature.mail.message.reader.api.css.DefaultCssClassNameProvider
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.GeneratedMessageCssStyleProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot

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
