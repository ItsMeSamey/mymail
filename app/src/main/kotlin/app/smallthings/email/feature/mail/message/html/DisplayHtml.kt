package app.smallthings.email.legacy.message.html

import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import org.intellij.lang.annotations.Language

class DisplayHtml(
    private val htmlSettings: HtmlSettings,
    private val cssClassNameProvider: CssClassNameProvider,
    private val cssStyleProviders: List<CssStyleProvider.Factory>,
) : HtmlHeadPrefixProvider {
    override val headPrefixHtml: String = MessageHtmlThemeSlot.HEAD_PREFIX_HTML

    override val headHtml: String
        @Language("HTML")
        get() = """
            |<meta name="viewport" content="width=device-width"/>
            |${cssStyleProviders.joinToString("\n") { it.create(htmlSettings).style }}
        """.trimMargin()

    fun wrapStatusMessage(status: CharSequence): String {
        return wrapMessageContent(
            "<div style=\"text-align:center; color: var(${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}, grey);\">" +
                "$status</div>",
            headPrefixHtml,
        )
    }

    /** [formattedText] is the escaped fragment produced by the plain-text MIME formatter. */
    fun wrapPlainTextForReader(formattedText: String): String = wrapMessageContent(formattedText, headPrefixHtml)

    @Language("HTML")
    fun wrapMessageContent(messageContent: CharSequence): String = wrapMessageContent(messageContent, "")

    private fun wrapMessageContent(messageContent: CharSequence, trustedPrefix: String): String {
        val displayHead = if (trustedPrefix.isEmpty()) headHtml else "$trustedPrefix\n$headHtml"
        // TODO(#10074): This should be consolidated in a single place. There are many places that
        //               build an HTML document to almost the same purpose (Viewer, Composer, etc).
        //               Current files that build the HTML document: this, HtmlProcessor.kt, and
        //               HtmlQuoteCreator.java (maybe).
        // Include a meta tag so the WebView will not use a fixed viewport width of 980 px
        return """
            |<html dir="auto">
            |  <head>
            |    $displayHead
            |  </head>
            |  <body class="${cssClassNameProvider.rootClassName} ${cssClassNameProvider.mainContentClassName}">
            |    $messageContent
            |  </body>
            |</html>
        """.trimMargin()
    }
}
