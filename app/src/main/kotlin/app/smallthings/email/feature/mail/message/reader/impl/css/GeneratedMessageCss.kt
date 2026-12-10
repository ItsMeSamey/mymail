package app.smallthings.email.feature.mail.message.reader.impl.css

import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.GeneratedMessageCssStyleProvider
import app.smallthings.email.legacy.message.html.SignatureWrapper
import org.intellij.lang.annotations.Language

internal class GeneratedMessageCss(
    cssClassNameProvider: CssClassNameProvider,
) : GeneratedMessageCssStyleProvider {

    private val pre = "pre.${cssClassNameProvider.plainTextMessagePreClassName}"
    private val signature = ".${cssClassNameProvider.signatureClassName}"
    // Compose exports the legacy class. In the namespaced reader it is a
    // signature only beneath the generated plain-text wrapper.
    private val generatedSignature = if (cssClassNameProvider.signatureClassName == SignatureWrapper.CSS_CLASS) {
        signature
    } else {
        "$signature, $pre .${SignatureWrapper.CSS_CLASS}"
    }

    @Language("HTML")
    override val style: String = """
        |<style>
        |  $generatedSignature { opacity: 0.5; }
        |  $pre {
        |    white-space: pre-wrap;
        |    word-wrap: break-word;
        |    font-family: sans-serif;
        |    margin-top: 0px;
        |  }
        |</style>
    """.trimMargin()

    class Factory(
        private val cssClassNameProvider: CssClassNameProvider,
    ) : GeneratedMessageCssStyleProvider.Factory {
        override fun create(htmlSettings: HtmlSettings) = GeneratedMessageCss(cssClassNameProvider)
    }
}
