package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeUtility.isSameMimeType
import app.smallthings.email.legacy.message.html.HtmlConverter

internal class PreviewTextExtractor {
    @Throws(PreviewExtractionException::class)
    fun extractPreview(textPart: Part): String {
        val text = MessageExtractor.getTextFromPart(textPart, MAX_CHARACTERS_CHECKED_FOR_PREVIEW)
            ?: throw PreviewExtractionException("Couldn't get text from part")

        return if (isSameMimeType(textPart.mimeType, "text/html")) {
            PreviewTextBackend.fromHtmlText(HtmlConverter.htmlToText(text))
        } else {
            val prepared = PreviewTextBackend.preparePlainText(text)
            PreviewTextBackend.finishPlainText(HtmlConverter.htmlToText(prepared))
        }
    }

    private companion object {
        const val MAX_CHARACTERS_CHECKED_FOR_PREVIEW = 8192L
    }
}

internal object PreviewTextBackend {
    init { MailNativeLibrary.load() }

    // Android and the test JVM use different default regex character classes.
    private val unicodeRegex = Regex("\\s").matches("\u2003")
    fun preparePlainText(text: String) = clean(text, 0, unicodeRegex)
    fun finishPlainText(text: String) = clean(text, 1, unicodeRegex)
    fun fromHtmlText(text: String) = clean(text, 2, unicodeRegex)

    @JvmStatic private external fun clean(text: String, phase: Int, unicodeRegex: Boolean): String
}
