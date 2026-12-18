package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.MessageHtmlSource
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider

/** Java callers supply platform CSS names; the shared converter owns all markup. */
object HtmlConverter {
    const val LEGACY_MAIL_CSS_CLASS = "k9mail"
    const val SIGNATURE_CLASS = "k9mail-signature"

    init { MailNativeLibrary.load() }

    private external fun plain(html: String): String
    private external fun quote(text: String, pre: String, border: String): String
    external fun cleanSignature(html: String): String
    external fun stripSignature(html: String): String

    @JvmStatic
    fun htmlToText(html: String): String = plain(html)

    @JvmStatic
    fun htmlToText(source: MessageHtmlSource): String = plain(source.html)

    @JvmStatic
    fun textToHtml(text: String): String {
        val css = DI.get<CssClassNameProvider>()
        return quote(text, css.plainTextMessagePreClassName, css.blockquoteDefaultBorderLeftColor)
    }
}
