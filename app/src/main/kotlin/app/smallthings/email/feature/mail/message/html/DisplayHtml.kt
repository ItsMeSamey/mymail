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
        get() = cssStyleProviders.joinToString(
            separator = "\n",
            prefix = "<meta name=\"viewport\" content=\"width=device-width\"/>\n",
        ) { it.create(htmlSettings).style }

    fun wrapStatusMessage(status: CharSequence): String {
        return wrapMessageContent(
            "<div style=\"text-align:center; color: var(${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}, grey);\">" +
                "${status.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}</div>",
            headPrefixHtml,
        )
    }

    /** [formattedText] is the escaped fragment produced by the plain-text MIME formatter. */
    fun wrapPlainTextForReader(formattedText: String): String = wrapMessageContent(formattedText, headPrefixHtml)

    @Language("HTML")
    fun wrapMessageContent(messageContent: CharSequence): String = wrapMessageContent(messageContent, "")

    private fun wrapMessageContent(messageContent: CharSequence, trustedPrefix: String): String {
        val head = headHtml
        // Append the fragment verbatim. Margin trimming would consume pipes in preformatted text.
        return buildString(messageContent.length + trustedPrefix.length + head.length + 192) {
            append("<html dir=\"auto\">\n  <head>\n    ")
            if (trustedPrefix.isNotEmpty()) append(trustedPrefix).append('\n')
            append(head).append("\n  </head>\n  <body class=\"")
            append(cssClassNameProvider.rootClassName).append(' ').append(cssClassNameProvider.mainContentClassName)
            append("\">\n    ").append(messageContent).append("\n  </body>\n</html>")
        }
    }
}
