package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Attribute
import org.jsoup.nodes.DataNode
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
        fun admit(original: String, start: Int, end: Int) {
            if (original.isEmpty() || isLocal(original)) return
            if (original.length > MAX_URL_CHARS || original !in distinctSources && distinctSources.size == MAX_DISTINCT_SOURCES) {
                unknownOrMissing = true
                return
            }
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
        fun inspectCss(css: String, locate: () -> ValueOffsets?) {
            if (css.isEmpty()) return
            var located = false
            var offsets: ValueOffsets? = null
            var proof: StringBuilder? = null
            var previous = 0
            ReaderCssBackgrounds.visit(css) { functionStart, urlStart, urlEnd, functionEnd ->
                if (!located) {
                    offsets = locate()
                    located = true
                }
                val position = offsets
                if (position == null) {
                    unknownOrMissing = true
                } else {
                    if (urlEnd - urlStart > MAX_URL_CHARS) {
                        unknownOrMissing = true
                    } else {
                        admit(css.substring(urlStart, urlEnd), position.at(urlStart), position.at(urlEnd))
                    }
                    if (!unknownOrMissing && css.length <= MAX_PROOF_CSS_CHARS) {
                        val text = proof ?: StringBuilder(css.length).also { proof = it }
                        text.append(css, previous, functionStart)
                        previous = functionEnd
                    }
                }
            }
            if (!unknownOrMissing) {
                val remaining = proof?.append(css, previous, css.length)?.toString() ?: css
                if (!hasOnlyKnownCssFunctions(remaining)) unknownOrMissing = true
            }
        }
        fun inspect(element: Element) {
            if (exhausted) return
            val tag = element.normalName()
            if (element.hasAttr("srcset") || element.hasAttr("poster") ||
                tag != "img" && element.hasAttr("src") || tag in RESOURCE_TAGS
            ) unknownOrMissing = true
            fun attribute(name: String) {
                if (!element.hasAttr(name)) return
                val range = element.attributes().sourceRange(name).valueRange()
                val raw = element.attr(name)
                val value = raw.trim(' ', '\t', '\r', '\n', '\u000c')
                if (value == raw) {
                    admit(value, range.startPos(), range.endPos())
                } else if (value.isNotEmpty() && !isLocal(value)) {
                    val offsets = ValueOffsets.locate(source, range.startPos(), range.endPos(), raw, attribute = true)
                    if (offsets == null) {
                        unknownOrMissing = true
                    } else {
                        val start = raw.indexOf(value)
                        admit(value, offsets.at(start), offsets.at(start + value.length))
                    }
                }
            }
            if (tag == "img") attribute("src")
            attribute("background")
            if (element.hasAttr("style")) {
                val css = element.attr("style")
                inspectCss(css) {
                    val range = element.attributes().sourceRange("style").valueRange()
                    ValueOffsets.locate(source, range.startPos(), range.endPos(), css, attribute = true)
                }
            }
            if (tag == "style") {
                val css = element.data()
                inspectCss(css) {
                    val data = if (element.childNodeSize() == 1) element.childNode(0) as? DataNode else null
                    val range = data?.sourceRange()
                    range?.let { ValueOffsets.locate(source, it.startPos(), it.endPos(), css, attribute = false) }
                }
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

    /** Map decoded value positions back to exact sender bytes, including jsoup's serialized attribute entities. */
    private class ValueOffsets(private val css: String, start: Int, private val encoded: Boolean) {
        private val base = start
        private var decoded = 0
        private var raw = start

        fun at(position: Int): Int {
            if (!encoded) return base + position
            raw += encodedValue(css.substring(decoded, position)).length
            decoded = position
            return raw
        }

        companion object {
            fun locate(source: String, start: Int, end: Int, css: String, attribute: Boolean): ValueOffsets? {
                if (start < 0 || end < start || end > source.length) return null
                fun matches(value: String) = value.length == end - start && source.regionMatches(start, value, 0, value.length)
                if (matches(css)) return ValueOffsets(css, start, false)
                if (attribute && matches(encodedValue(css))) return ValueOffsets(css, start, true)
                return null
            }

            private fun encodedValue(value: String): String {
                // A non-boolean attribute always serializes as v="...".
                val attribute = Attribute("v", value).html()
                return attribute.substring(3, attribute.length - 1)
            }
        }
    }

    // Preserve consent for imports, quoted resources, escaped names and unfamiliar functions.
    private fun hasOnlyKnownCssFunctions(css: String): Boolean =
        css.length <= MAX_PROOF_CSS_CHARS && css.none { it in AMBIGUOUS_CSS } && !css.contains("/*") &&
            FUNCTION.findAll(css).all { it.groupValues[1].lowercase() in TEXT_AND_LAYOUT_FUNCTIONS }

    private fun isLocal(value: String): Boolean =
        value.startsWith("cid:", ignoreCase = true) || value.startsWith("data:", ignoreCase = true)

    // Bound per-document resolver and projection metadata. Unadmitted sources keep their sender value
    // and the ordinary consent action. The message itself has no size cutoff.
    private const val MAX_DISTINCT_SOURCES = 128
    private const val MAX_OCCURRENCES = 1024
    private const val MAX_URL_CHARS = 8192
    private const val MAX_PROOF_CSS_CHARS = 8192
    private val ALIAS = Regex("cid:[a-z0-9-]+")
    private val FUNCTION = Regex("""(?<![\w-])([\w-]*)\(""")
    private const val AMBIGUOUS_CSS = "@\\'\""
    private val TEXT_AND_LAYOUT_FUNCTIONS = setOf("where", "not", "var", "rgb", "rgba", "hsl", "hsla", "calc", "min", "max", "clamp")
    private val RESOURCE_TAGS = setOf("link", "source", "object", "embed", "video", "iframe", "picture")
}
