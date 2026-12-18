package app.smallthings.email.compat.html.cleaner

import app.smallthings.email.backend.MailNativeLibrary

/** Immutable input shared by the display, preview and attachment projections. */
class MessageHtmlSource(val html: String)

/** Only app-owned head markup and body classes cross separately from the untrusted source. */
internal object HtmlSanitizer {
    init { MailNativeLibrary.load() }

    external fun evidence(decoded: String, plain: Boolean): Int

    private external fun clean(
        html: String, generated: Boolean, prefix: String?, head: String, classes: Array<String>,
    ): String

    fun display(html: String, generated: Boolean, policy: HtmlDisplayPolicy): String =
        clean(html, generated, policy.generatedPrefix, policy.head, policy.classes.toTypedArray())
}
