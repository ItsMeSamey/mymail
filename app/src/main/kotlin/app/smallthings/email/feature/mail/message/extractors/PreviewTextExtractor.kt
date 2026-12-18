package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeUtility.isSameMimeType

internal class PreviewTextExtractor {
    fun extractPreview(textPart: Part): String? {
        val text = MessageExtractor.getTextFromPart(textPart, MAX_CHARACTERS_CHECKED_FOR_PREVIEW)
            ?: return null

        val html = isSameMimeType(textPart.mimeType, "text/html")
        return PreviewTextBackend.excerpt(text, html)
    }

    private companion object {
        const val MAX_CHARACTERS_CHECKED_FOR_PREVIEW = 8192L
    }
}

internal object PreviewTextBackend {
    init { MailNativeLibrary.load() }

    // Android and the test JVM use different default regex character classes.
    private val unicodeRegex = Regex("\\s").matches("\u2003")
    fun excerpt(text: String, html: Boolean) = excerptV1(text, html, unicodeRegex)

    @JvmStatic private external fun excerptV1(text: String, html: Boolean, unicodeRegex: Boolean): String
}
