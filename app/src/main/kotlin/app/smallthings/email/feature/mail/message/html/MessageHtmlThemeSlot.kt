package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider

/**
 * A display-only insertion point created by the app after sanitization.
 *
 * Only the empty slot at the start of the generated head is replaced. Sender text elsewhere and
 * previously projected documents remain byte-for-byte unchanged; this never reparses message HTML.
 */
object MessageHtmlThemeSlot {
    private const val START = "<!--smallthings-email-native-defaults-start-->"
    private const val END = "<!--smallthings-email-native-defaults-end-->"
    const val HEAD_PREFIX_HTML = START + END
    const val STATUS_COLOR_VARIABLE = "--smallthings-email-generated-status-color"

    init { MailNativeLibrary.load() }

    // Only app-owned style inputs; never a sender-supplied head or a message document.
    // The platform's trim routines retain its exact whitespace and newline semantics.
    private external fun sheet(kind: Int, vararg fields: String): String

    // A custom provider may use getters. Bind them in the exact declaration order.
    internal fun globalStyle(names: CssClassNameProvider): String = with(names) {
        sheet(0, rootClassName, rootClassName, mainContentClassName,
            rootClassName, mainContentClassName, rootClassName, mainContentClassName,
            rootClassName, mainContentClassName, blockquoteDefaultBorderLeftColor).trimMargin()
    }

    internal val legacyDarkStyle by lazy { sheet(1) }

    internal fun generatedStyle(names: CssClassNameProvider): String = with(names) {
        sheet(2, plainTextMessagePreClassName, signatureClassName,
            signatureClassName, HtmlConverter.SIGNATURE_CLASS).trimMargin()
    }

    internal fun originalCanvas() = sheet(3)
    internal fun originalGenerated() = sheet(4)

    external fun canvasSheet(dark: Boolean, paper: Int, ink: Int, link: Int, fallback: Int, share: Int): String
    external fun paletteSheet(reader: Boolean, dark: Boolean, background: Int, ink: Int,
        outline: Int, muted: Int, primary: Int, tertiary: Int, quote: String): String

    external fun isGeneratedReaderDocument(html: String): Boolean
    private external fun render(html: String, canvas: String?, defaults: String?, remote: Boolean): String?

    fun project(html: String, trustedCss: String): String =
        render(html, null, trustedCss, true) ?: html

    /** Project onto one display copy. Author rules follow the low-specificity reader defaults. */
    fun projectReader(html: String, canvasCss: String, generatedCss: () -> String): String =
        projectReader(html, canvasCss, allowRemoteImages = true, generatedCss = generatedCss) ?: html

    /** A null result cannot establish the image policy on a recognized reader head. */
    fun projectReader(
        html: String,
        canvasCss: String,
        allowRemoteImages: Boolean,
        generatedCss: () -> String,
    ): String? {
        val defaults = if (isGeneratedReaderDocument(html)) generatedCss() else null
        return render(html, canvasCss, defaults, allowRemoteImages)
    }
}
