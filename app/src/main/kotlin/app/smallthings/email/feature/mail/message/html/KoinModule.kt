package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.MessageHtmlSource
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.common.inject.getList
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import org.intellij.lang.annotations.Language
import org.koin.dsl.module

val htmlModule = module {
    factory {
        HtmlProcessorFactory(
            featureFlagProvider = get(),
            cssClassNameProvider = get(),
            displayHtmlFactory = get(),
        )
    }
    factory {
        DisplayHtmlFactory(
            cssClassNameProvider = get(),
            cssStyleProviders = getList(),
        )
    }
}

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

class DisplayHtmlFactory(
    private val cssClassNameProvider: CssClassNameProvider,
    private val cssStyleProviders: List<CssStyleProvider.Factory>,
) {
    fun create(settings: HtmlSettings): DisplayHtml = DisplayHtml(
        htmlSettings = settings,
        cssClassNameProvider = cssClassNameProvider,
        cssStyleProviders = cssStyleProviders,
    )
}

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

class HtmlProcessorFactory(
    private val featureFlagProvider: FeatureFlagProvider,
    private val cssClassNameProvider: CssClassNameProvider,
    private val displayHtmlFactory: DisplayHtmlFactory,
) {
    fun create(settings: HtmlSettings): HtmlProcessor {
        val displayHtml = displayHtmlFactory.create(settings)
        val customClasses =
            if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
                setOf(cssClassNameProvider.rootClassName, cssClassNameProvider.mainContentClassName)
            } else {
                // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
                emptySet()
            }
        return HtmlProcessor(customClasses, displayHtml)
    }
}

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

object UriMatcher {
    init { MailNativeLibrary.load() }

    private external fun ranges(text: String): IntArray

    internal fun <T> findUris(text: CharSequence, range: (Int, Int) -> T): List<T> = buildList {
        val pairs = ranges(text.toString())
        for (i in pairs.indices step 2) add(range(pairs[i], pairs[i + 1]))
    }

    internal fun endOfUri(text: CharSequence, startPos: Int): Int? {
        require(startPos in text.indices) { "Invalid 'startPos' value" }
        val pairs = ranges(text.toString())
        for (i in pairs.indices step 2) if (pairs[i] == startPos) return pairs[i + 1]
        return null
    }

    fun isValidUri(text: CharSequence): Boolean = text.isNotEmpty() && endOfUri(text, 0) == text.length
}
