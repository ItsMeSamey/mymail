package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.parser.StreamParser

/** Projects already-sanitized display HTML. Only parsed image source values may change. */
object ReaderImageSources {
    data class Projection(val html: String, val allExternalImagesCached: Boolean)

    fun project(source: String, replacement: (String) -> String?): Projection {
        val edits = ArrayList<Pair<IntRange, String>>()
        var unknownOrMissing = false
        val visited = mutableSetOf<Int>()
        val distinctSources = mutableSetOf<String>()
        var exhausted = false
        fun inspect(element: Element) {
            if (!unknownOrMissing && mayHaveOtherImageSource(element)) unknownOrMissing = true
            if (element.normalName() != "img" || !element.hasAttr("src")) return
            val original = element.attr("src").trim()
            if (original.isEmpty() || isLocal(original)) return
            if (original.length > MAX_URL_CHARS || original !in distinctSources && distinctSources.size == MAX_DISTINCT_SOURCES) {
                unknownOrMissing = true
                return
            }
            val range = element.attributes().sourceRange("src").valueRange()
            val start = range.startPos()
            val end = range.endPos()
            if (start < 0 || end <= start || end > source.length) {
                unknownOrMissing = true
                return
            }
            if (start in visited) return
            if (visited.size == MAX_OCCURRENCES) {
                unknownOrMissing = true
                exhausted = true
                return
            }
            visited.add(start)
            distinctSources.add(original)
            val value = replacement(original)
            if (value == null) {
                unknownOrMissing = true
            } else {
                require(ALIAS.matches(value))
                edits.add((start until end) to value)
            }
        }
        StreamParser(Parser.htmlParser().setTrackPosition(true)).use { parser ->
            parser.parse(source, "")
            val elements = parser.iterator()
            while (!exhausted && elements.hasNext()) {
                val element = elements.next()
                // Foster-parented nodes can appear in a closed subtree without being emitted individually.
                if (element.childrenSize() == 0) inspect(element) else element.getAllElements().forEach(::inspect)
                if (element.parent() != null) element.remove()
            }
        }
        if (edits.isEmpty()) return Projection(source, false)
        val html = buildString(source.length) {
            var offset = 0
            for ((span, value) in edits.sortedBy { it.first.first }) {
                if (span.first < offset) {
                    unknownOrMissing = true
                    continue
                }
                append(source, offset, span.first)
                append(value)
                offset = span.last + 1
            }
            append(source, offset, source.length)
        }
        return Projection(html, !unknownOrMissing)
    }

    private fun mayHaveOtherImageSource(element: Element): Boolean {
        if (element.hasAttr("srcset") || element.hasAttr("poster") ||
            element.hasAttr("background") && !isLocal(element.attr("background")) ||
            element.normalName() != "img" && element.hasAttr("src") ||
            element.normalName() in RESOURCE_TAGS
        ) return true
        if (element.hasAttr("style") && !hasOnlyKnownCssFunctions(element.attr("style"))) return true
        return element.normalName() == "style" && !hasOnlyKnownCssFunctions(element.data())
    }

    // Preserve consent for imports, quoted resources, escaped names and unfamiliar functions.
    private fun hasOnlyKnownCssFunctions(css: String): Boolean =
        css.length <= 8192 && css.none { it in AMBIGUOUS_CSS } && !css.contains("/*") &&
            FUNCTION.findAll(css).all { it.groupValues[1].lowercase() in TEXT_AND_LAYOUT_FUNCTIONS }

    private fun isLocal(value: String): Boolean =
        value.startsWith("cid:", ignoreCase = true) || value.startsWith("data:", ignoreCase = true)

    // Bound per-document resolver and projection metadata. Unadmitted sources keep their sender value
    // and the ordinary consent action. The message itself has no size cutoff.
    private const val MAX_DISTINCT_SOURCES = 128
    private const val MAX_OCCURRENCES = 1024
    private const val MAX_URL_CHARS = 8192
    private val ALIAS = Regex("cid:[a-z0-9-]+")
    private val FUNCTION = Regex("""(?<![\w-])([\w-]*)\(""")
    private const val AMBIGUOUS_CSS = "@\\'\""
    private val TEXT_AND_LAYOUT_FUNCTIONS = setOf("where", "not", "var", "rgb", "rgba", "hsl", "hsla", "calc", "min", "max", "clamp")
    private val RESOURCE_TAGS = setOf("link", "source", "object", "embed", "video", "iframe", "picture")
}
