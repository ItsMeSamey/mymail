package app.smallthings.email.legacy.view

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Selector

/** Plain white newsletter wrappers on the uninterrupted, full-width path from the page.
 * Ambiguous CSS, constrained cards and painted islands retain their authored paper.
 */
internal object NewsletterPagePaper {
    private val selector = Regex("""(?:[a-zA-Z][\w-]*|\*)?(?:[.#][\w-]+)*""")
    private val viewportQuery = Regex(
        """@media\s*(?:screen\s+and\s*)?\(\s*(?:min|max)-width\s*:\s*\d+(?:\.\d+)?(?:px|em|rem)\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val typeDeclaration = Regex(
        """(?:font-size|line-height|font-weight|font-style)\s*:\s*[a-z0-9.%+-]+(?:\s*!important)?""",
        RegexOption.IGNORE_CASE,
    )
    private const val READER_EXCLUDED = ":where(html:not([data-email-reader])) "
    private val containers = setOf("table", "tbody", "thead", "tfoot", "tr", "td", "div")
    private val inert = setOf("border-collapse", "border-spacing", "vertical-align", "text-align",
        "white-space", "overflow-wrap", "user-select", "-webkit-user-select", "box-sizing", "color", "line-height")

    private class Box(val element: Element) {
        var safe = true
        var white = false
        var wide = false

        fun width(value: String) {
            if (value == "100%") wide = true else safe = false
        }

        fun fill(value: String) {
            if (AuthoredNewsletterTheme.color(value) == 0xffffff) white = true
            else if (value != "transparent" && value != "none") safe = false
        }

        fun declarations(css: String) {
            for (part in AuthoredNewsletterTheme.split(css, ';')) {
                if (part.isBlank()) continue
                val name = part.substringBefore(':').trim().lowercase()
                val value = part.substringAfter(':', "").trim().lowercase().removeSuffix("!important").trim()
                when {
                    name == "width" || name == "inline-size" -> width(value)
                    name == "background" || name == "background-color" -> fill(value)
                    name == "background-image" -> if (value != "none") safe = false
                    name == "margin" || name.startsWith("margin-") -> if (value != "0" && value != "0px") safe = false
                    name == "padding" || name.startsWith("padding-") -> if (element.normalName() != "td" && value != "0" && value != "0px") safe = false
                    name == "display" -> if (value != "block" || element.normalName() !in setOf("html", "body", "div")) safe = false
                    name !in inert && !name.startsWith("font") -> safe = false
                }
            }
        }
    }

    /** A viewport rule that changes only type cannot give a page wrapper its own paper. */
    private fun afterTypographyRules(css: String, start: Int): Int? {
        var cursor = start
        while (cursor < css.length) {
            while (cursor < css.length && css[cursor].isWhitespace()) cursor++
            if (cursor == css.length) return null
            if (css[cursor] == '}') return cursor + 1
            val open = css.indexOf('{', cursor)
            if (open < 0 || !css.substring(cursor, open).split(',').all { it.isNotBlank() && selector.matches(it.trim()) }) return null
            val close = css.indexOf('}', open + 1)
            if (close < 0) return null
            if (!css.substring(open + 1, close).split(';').all {
                    it.isBlank() || typeDeclaration.matches(it.trim())
                }
            ) return null
            cursor = close + 1
        }
        return null
    }

    fun find(doc: Document): List<Element> {
        val body = doc.body()
        val root = body.parent() ?: return emptyList()
        val boxes = mutableListOf(Box(root), Box(body))
        var el = body
        while (boxes.size < 24 && el.childrenSize() == 1 && el.textNodes().all { it.isBlank }) {
            el = el.child(0)
            if (el.normalName() !in containers) break
            boxes += Box(el)
        }
        if (boxes.none { it.element.normalName() == "table" } || doc.selectFirst("link[rel~=stylesheet]") != null) return emptyList()
        var selectors = 0
        for (sheet in doc.select("style")) {
            val css = sheet.data().trim()
            if (sheet.attr("type").trim().lowercase() !in setOf("", "text/css")) continue
            if (css.isEmpty() || sheet.attr("media").trim().equals("print", true)) continue
            if (sheet.attr("media").trim().lowercase() !in setOf("", "all", "screen")) return emptyList()
            if (css.length > 32_768 || '\\' in css || "/*" in css) return emptyList()
            var cursor = 0
            while (cursor < css.length) {
                val open = css.indexOf('{', cursor)
                if (open < 0) return emptyList()
                val header = css.substring(cursor, open).trim()
                if (viewportQuery.matches(header)) {
                    cursor = afterTypographyRules(css, open + 1) ?: return emptyList()
                    continue
                }
                val close = css.indexOf('}', open + 1)
                if (close < 0) return emptyList()
                val declarations = css.substring(open + 1, close)
                if ('@' in header || '@' in declarations || '{' in declarations || '}' in header) return emptyList()
                for (raw in header.split(',')) {
                    if (++selectors > 128) return emptyList()
                    val target = raw.trim()
                    if (target.startsWith(READER_EXCLUDED)) continue
                    val base = target.removeSuffix("::after").removeSuffix(":after")
                    if (base.isEmpty() || base.length > 140 || !base.split(' ').all { it.isEmpty() || selector.matches(it) }) return emptyList()
                    val evaluator = try {
                        Selector.evaluatorOf(base)
                    } catch (_: Selector.SelectorParseException) {
                        return emptyList()
                    }
                    for (box in boxes) {
                        if (box.element.`is`(evaluator)) {
                            if (base != target) box.safe = false else box.declarations(declarations)
                        }
                    }
                }
                cursor = close + 1
            }
        }
        val page = mutableListOf<Element>()
        for (box in boxes) {
            val element = box.element
            if (element.hasAttr("width")) box.width(element.attr("width").trim())
            if (element.hasAttr("bgcolor")) box.fill(element.attr("bgcolor").trim())
            if (element.hasAttr("background") || listOf("border", "hspace", "vspace", "marginwidth", "leftmargin", "rightmargin").any {
                    element.hasAttr(it) && element.attr(it) != "0"
                }) break
            box.declarations(element.attr("style"))
            if (!box.safe || element.normalName() == "table" && !box.wide) break
            if (box.white) {
                if (element.normalName() !in setOf("body", "table", "div")) break
                page.add(element)
            }
        }
        return page.takeIf { nodes -> nodes.any { it.normalName() == "table" } }.orEmpty()
    }
}
