package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Document

internal data class HtmlDisplayPolicy(val head: String, val generatedPrefix: String?, val classes: List<String>) {
    val characters: Long = head.length.toLong() + (generatedPrefix?.length ?: 0) + classes.sumOf { it.length.toLong() }
}

class HtmlProcessor(
    private val customClasses: Set<String>,
    private val htmlHeadProvider: HtmlHeadProvider,
) {
    private val htmlSanitizer = HtmlSanitizer()

    fun processForDisplay(html: String): String = processForDisplay(html, false, null)

    /** Only for content generated entirely from escaped plain text or trusted app-owned markup. */
    fun processGeneratedContentForDisplay(html: String): String = processForDisplay(html, true, null)

    fun processForDisplay(html: String, generatedContent: Boolean, owner: ReaderHtmlCache.Message?): String {
        val policy = HtmlDisplayPolicy(htmlHeadProvider.headHtml,
            (htmlHeadProvider as? HtmlHeadPrefixProvider)?.headPrefixHtml, customClasses.toList())
        fun render(): String = htmlSanitizer.sanitize(html).apply {
            if (generatedContent) policy.generatedPrefix?.let { head().prepend(it) }
            head().append(policy.head)
            policy.classes.forEach(body()::addClass)
        }.toCompactString()
        return if (owner == null) render() else owner.cache.render(owner, html, policy, generatedContent, ::render)
    }

    private fun Document.toCompactString(): String {
        outputSettings().prettyPrint(false).indentAmount(0)
        return html()
    }
}
