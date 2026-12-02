package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** A single decoded MIME part. Its parsed tree is local to extraction and is never stored in the reader cache. */
class MessageHtmlSource(val html: String) {
    internal val document: Document by lazy { Jsoup.parse(html) }
}

internal class HtmlSanitizer {
    private val headCleaner = HeadCleaner()
    private val bodyCleaner = BodyCleaner()

    fun sanitize(
        html: String,
        identifyReaderProse: Boolean = false,
        displayBodyClasses: List<String> = emptyList(),
    ): Document {
        return sanitize(Jsoup.parse(html), identifyReaderProse, displayBodyClasses)
    }

    fun sanitize(dirtyDocument: Document, identifyReaderProse: Boolean, displayBodyClasses: List<String>): Document {
        val cleanedDocument = bodyCleaner.clean(dirtyDocument, identifyReaderProse, displayBodyClasses)
        headCleaner.clean(dirtyDocument, cleanedDocument)
        return cleanedDocument
    }
}
