package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class HtmlSanitizer {
    private val headCleaner = HeadCleaner()
    private val bodyCleaner = BodyCleaner()

    fun sanitize(
        html: String,
        identifyReaderProse: Boolean = false,
        displayBodyClasses: List<String> = emptyList(),
    ): Document {
        val dirtyDocument = Jsoup.parse(html)
        val cleanedDocument = bodyCleaner.clean(dirtyDocument, identifyReaderProse, displayBodyClasses)
        headCleaner.clean(dirtyDocument, cleanedDocument)
        return cleanedDocument
    }
}
