package app.smallthings.email.feature.mail.message.composer.internal.signature

import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer
import app.smallthings.email.legacy.message.html.HtmlConverter

/** Outgoing signatures use the same allowlist as the desktop composer. */
internal class DefaultHtmlSignatureSanitizer : HtmlSignatureSanitizer {
    override fun sanitize(html: String): String = HtmlConverter.cleanSignature(html)
}
