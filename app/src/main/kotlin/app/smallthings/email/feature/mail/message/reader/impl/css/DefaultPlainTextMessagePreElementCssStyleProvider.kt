package app.smallthings.email.feature.mail.message.reader.impl.css

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.PlainTextMessagePreElementCssStyleProvider
import org.intellij.lang.annotations.Language

class DefaultPlainTextMessagePreElementCssStyleProvider(
    cssClassNameProvider: CssClassNameProvider,
) : PlainTextMessagePreElementCssStyleProvider {

    @Language("HTML")
    override val style: String = """
        |<style>
        |  pre.${cssClassNameProvider.plainTextMessagePreClassName} {
        |    white-space: pre-wrap;
        |    word-wrap: break-word;
        |    font-family: sans-serif;
        |    margin-top: 0px;
        |  }
        |</style>
    """.trimMargin()

    class Factory(
        private val cssClassNameProvider: CssClassNameProvider,
    ) : PlainTextMessagePreElementCssStyleProvider.Factory {
        override fun create(htmlSettings: HtmlSettings): PlainTextMessagePreElementCssStyleProvider {
            return DefaultPlainTextMessagePreElementCssStyleProvider(
                cssClassNameProvider = cssClassNameProvider,
            )
        }
    }
}
