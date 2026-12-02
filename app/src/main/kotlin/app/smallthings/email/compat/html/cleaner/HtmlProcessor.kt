package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Document

internal data class HtmlDisplayPolicy(val head: String, val generatedPrefix: String?, val classes: List<String>) {
    val characters: Long = head.length.toLong() + (generatedPrefix?.length ?: 0) + classes.sumOf { it.length.toLong() }
}

class HtmlProcessor(
    private val customClasses: Set<String>,
    private val htmlHeadProvider: HtmlHeadProvider,
) {
    companion object {
        /** Includes the attribute name, quotes and any HTML entity escapes jsoup writes. */
        const val MAX_ROOT_CLASS_ATTRIBUTE_LENGTH = 512
    }

    private val htmlSanitizer = HtmlSanitizer()

    fun processForDisplay(html: String): String = processForDisplay(html, false, null)

    /** Only for content generated entirely from escaped plain text or trusted app-owned markup. */
    fun processGeneratedContentForDisplay(html: String): String = processForDisplay(html, true, null)

    fun processForDisplay(html: String, generatedContent: Boolean, owner: ReaderHtmlCache.Message?): String =
        processForDisplay(MessageHtmlSource(html), generatedContent, owner)

    fun processAuthoredForDisplay(source: MessageHtmlSource, owner: ReaderHtmlCache.Message?): String =
        processForDisplay(source, false, owner)

    private fun processForDisplay(source: MessageHtmlSource, generatedContent: Boolean, owner: ReaderHtmlCache.Message?): String {
        val policy = displayPolicy()
        fun render(): String {
            if (!generatedContent && owner != null && owner.canonicalRoot > 0) {
                RenderedMessageCache.readCanonical(owner, policy, source.html)?.let { return it }
            }
            return sanitizeForDisplay(source, generatedContent, policy)
        }
        return if (owner == null) render() else owner.cache.render(owner, source.html, policy, generatedContent, ::render)
    }

    /**
     * Best-effort preparation of authored HTML. The admission callback must be a lock-free lease check.
     * The selected reader still supplies the authoritative source and identity to [processForDisplay].
     */
    fun prepareReaderHtml(html: String, owner: ReaderHtmlCache.Message, isStillEligible: () -> Boolean): Boolean {
        return prepareReaderHtmlForDisplay(html, owner, isStillEligible) != null
    }

    fun prepareReaderHtmlForDisplay(
        html: String,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        return prepareReaderDocumentForDisplay(html, false, owner, isStillEligible)
    }

    fun prepareReaderDocumentForDisplay(
        html: String,
        generated: Boolean,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        if (html.length > ReaderHtmlCache.MAX_INPUT_CHARS || !isStillEligible()) return null
        val policy = displayPolicy()
        return owner.cache.prepareDocument(owner, html, policy, generated, isStillEligible) {
            sanitizeForDisplay(MessageHtmlSource(html), generated, policy)
        }
    }

    fun passiveReaderDocumentForDisplay(
        html: String,
        generated: Boolean,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        fun current() = isStillEligible() && owner.generation == owner.cache.currentGeneration()
        if (html.length > ReaderHtmlCache.MAX_INPUT_CHARS || !current()) return null
        val policy = displayPolicy()
        val cached = owner.cache.peekDocument(owner, html, policy, generated)
        if (!current()) return null
        val result = cached ?: sanitizeForDisplay(MessageHtmlSource(html), generated, policy)
        if (!generated && owner.canonicalRoot > 0 && current()) {
            owner.canonicalAddress = RenderedMessageCache.canonicalAddress(owner, policy, html)
        }
        return result.takeIf { current() }
    }

    @JvmName("readerDisplayPolicy")
    internal fun displayPolicy(): HtmlDisplayPolicy = HtmlDisplayPolicy(
        htmlHeadProvider.headHtml,
        (htmlHeadProvider as? HtmlHeadPrefixProvider)?.headPrefixHtml,
        customClasses.toList(),
    )

    private fun sanitizeForDisplay(source: MessageHtmlSource, generatedContent: Boolean, policy: HtmlDisplayPolicy): String =
        htmlSanitizer.sanitize(
            source.document,
            identifyReaderProse = !generatedContent && policy.generatedPrefix != null,
            displayBodyClasses = policy.classes,
        ).apply {
            if (generatedContent) policy.generatedPrefix?.let { head().prepend(it) }
            head().append(policy.head)
            policy.classes.forEach(body()::addClass)
        }.toCompactString()

    private fun Document.toCompactString(): String {
        outputSettings().prettyPrint(false).indentAmount(0)
        return html()
    }
}
