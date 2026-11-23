package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Document

class HtmlProcessor(
    private val customClasses: Set<String>,
    private val htmlHeadProvider: HtmlHeadProvider,
) {
    private val htmlSanitizer = HtmlSanitizer()

    fun processForDisplay(html: String): String = processForDisplay(html, generatedContent = false)

    /** Only for content generated entirely from escaped plain text or trusted app-owned markup. */
    fun processGeneratedContentForDisplay(html: String): String = processForDisplay(html, generatedContent = true)

    private fun processForDisplay(html: String, generatedContent: Boolean): String {
        return htmlSanitizer.sanitize(html)
            .addCustomHeadContents(generatedContent)
            .addCustomClasses()
            .toCompactString()
    }

    private fun Document.addCustomHeadContents(generatedContent: Boolean) = apply {
        if (generatedContent) {
            (htmlHeadProvider as? HtmlHeadPrefixProvider)?.headPrefixHtml?.let { head().prepend(it) }
        }
        head().append(htmlHeadProvider.headHtml)
    }

    private fun Document.toCompactString(): String {
        outputSettings()
            .prettyPrint(false)
            .indentAmount(0)

        return html()
    }

    private fun Document.addCustomClasses() = apply {
        if (customClasses.isNotEmpty()) {
            body().apply {
                customClasses.forEach(::addClass)
            }
        }
    }
}
