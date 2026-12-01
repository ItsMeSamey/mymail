package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.select.Evaluator
import org.jsoup.select.Selector

/** Finds text boxes that reach a physical page edge. Artwork and sender-inset content keep their box. */
internal object ReaderTextEdges {
    private const val LEFT = 1
    private const val RIGHT = 2
    private const val BOTH = LEFT or RIGHT
    private val spaces = Regex("""\s+""")
    private val zero = Regex("""0+(?:\.0+)?(?:px|em|rem|%)?""")
    private val selector = Regex("""(?:[\w*-]+)?(?:[.#][\w-]+)*""")
    private val blocks = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "td", "th", "blockquote")
    private val inline = setOf("a", "b", "br", "cite", "code", "em", "font", "i", "kbd", "q", "s", "small", "span", "strong", "sub", "sup", "u")
    private val containers = setOf("body", "table", "tbody", "thead", "tfoot", "tr", "section", "article")
    private val geometry = Regex("""(?:^|;)\s*(?:padding|margin|border|width|inline-size|max-|min-|inset|float|display|position|direction|writing-mode|transform|text-indent|all\s*:|align-|justify-|grid|column|flex|gap|box-shadow)""", RegexOption.IGNORE_CASE)
    private data class Rule(val selector: Evaluator, val css: String)

    private fun rules(sources: List<String>): List<Rule>? {
        val rules = mutableListOf<Rule>()
        for (source in sources) {
            if ("/*" in source || '\\' in source) return null
            var offset = 0
            while (offset < source.length) {
                val open = source.indexOf('{', offset)
                if (open < 0) {
                    if (source.substring(offset).isNotBlank()) return null
                    break
                }
                val close = source.indexOf('}', open + 1)
                if (close < 0) return null
                val css = source.substring(open + 1, close)
                if ('{' in css) return null
                if (geometry.containsMatchIn(css)) {
                    for (raw in source.substring(offset, open).split(',')) {
                        val name = raw.trim()
                        if (name.isEmpty() || name.length > 96 || !selector.matches(name) || rules.size >= 32) return null
                        rules += Rule(Selector.evaluatorOf(name), css)
                    }
                }
                offset = close + 1
            }
        }
        return rules
    }

    private class Box(var edges: Int, var rtl: Boolean) {
        var fullWidth = false
        var authoredMargins = 0
        fun apply(css: String) {
            if (!geometry.containsMatchIn(css)) return
            for (part in css.split(';')) {
                val key = part.substringBefore(':').trim().lowercase()
                val value = part.substringAfter(':', "").substringBefore('!').trim().lowercase()
                if (key == "width" || key == "inline-size") {
                    if (value == "100%") fullWidth = true else edges = 0
                } else if (key == "direction") {
                    if (value == "ltr" || value == "rtl") rtl = value == "rtl" else edges = 0
                }
            }
            for (part in css.split(';')) {
                val key = part.substringBefore(':').trim().lowercase()
                val value = part.substringAfter(':', "").substringBefore('!').trim().lowercase()
                authoredMargins = authoredMargins or when (key) {
                    "margin", "margin-inline" -> BOTH
                    "margin-left" -> LEFT
                    "margin-right" -> RIGHT
                    else -> 0
                }
                if (zero.matches(value)) continue
                val start = if (rtl) RIGHT else LEFT
                val end = BOTH xor start
                val mask = when (key) {
                    "margin", "padding" -> {
                        val v = value.split(spaces)
                        val right = v.getOrElse(1) { v.first() }
                        val left = v.getOrElse(3) { right }
                        (if (zero.matches(left)) 0 else LEFT) or (if (zero.matches(right)) 0 else RIGHT)
                    }
                    "padding-left", "margin-left", "border-left", "border-left-width" -> LEFT
                    "padding-right", "margin-right", "border-right", "border-right-width" -> RIGHT
                    "margin-inline-start", "padding-inline-start" -> start
                    "margin-inline-end", "padding-inline-end" -> end
                    "margin-inline", "padding-inline" -> {
                        val v = value.split(spaces)
                        (if (zero.matches(v.first())) 0 else start) or (if (zero.matches(v.last())) 0 else end)
                    }
                    "width", "inline-size", "border-collapse", "direction" -> 0
                    "display" -> if (value in setOf("block", "table", "table-cell", "table-row", "table-row-group")) 0 else BOTH
                    else -> if (key.endsWith("-top") || key.endsWith("-bottom") || key.contains("-block") ||
                        !geometry.containsMatchIn("$key:")) 0 else BOTH
                }
                edges = edges and mask.inv()
            }
        }
    }

    fun mark(body: Element, sources: List<String>, displayClasses: List<String>) {
        if (body.hasAttr("data-email-reader-prose")) return
        val rules = rules(sources) ?: return
        val renderedBody = if (rules.isEmpty() || displayClasses.isEmpty()) body else body.shallowClone().apply {
            displayClasses.forEach(::addClass)
        }
        var budget = 384
        val marks = mutableListOf<Pair<Element, Int>>()
        fun isTextRun(el: Element, depth: Int): Boolean {
            if (depth > 24 || --budget < 0) return false
            var text = false
            for (child in el.childNodes()) {
                if (--budget < 0) return false
                when (child) {
                    is TextNode -> text = text || !child.isBlank
                    is Element -> {
                        if (child.normalName() !in inline || geometry.containsMatchIn(child.attr("style")) ||
                            rules.any { child.`is`(it.selector) }) return false
                        if (child.normalName() != "br") {
                            if (!isTextRun(child, depth + 1)) return false
                            text = true
                        }
                    }
                }
            }
            return text
        }
        fun visit(el: Element, edges: Int, rtl: Boolean, depth: Int, cellPadding: Boolean) {
            if (edges == 0 || depth > 24 || --budget < 0 || el.hasAttr("data-email-reader-prose")) return
            val name = el.normalName()
            if (name !in blocks && name !in containers) return
            if (el.attr("dir").equals("auto", true)) return
            val box = Box(edges, when (el.attr("dir")) { "ltr" -> false; "rtl" -> true; else -> rtl })
            if (el.hasAttr("width")) {
                if (el.attr("width") == "100%") box.fullWidth = true else return
            }
            if (el.hasAttr("marginwidth") && !zero.matches(el.attr("marginwidth"))) return
            if (el.hasAttr("leftmargin") && !zero.matches(el.attr("leftmargin"))) box.edges = box.edges and LEFT.inv()
            if (el.hasAttr("rightmargin") && !zero.matches(el.attr("rightmargin"))) box.edges = box.edges and RIGHT.inv()
            val selectorTarget = if (el === body) renderedBody else el
            for (rule in rules) if (selectorTarget.`is`(rule.selector)) box.apply(rule.css)
            box.apply(el.attr("style"))
            if (name == "blockquote") box.edges = box.edges and box.authoredMargins
            if (box.edges == 0 || name == "table" && (!box.fullWidth ||
                    listOf("cellspacing", "border").any { el.hasAttr(it) && !zero.matches(el.attr(it)) })) return
            if (cellPadding && name in setOf("td", "th")) return
            val children = el.children()
            if (children.size > budget) { budget = -1; return }
            if (name in blocks && children.all { it.normalName() in inline } && isTextRun(el, depth)) {
                marks.add(el to box.edges)
                return
            }
            val padding = if (name == "table") el.hasAttr("cellpadding") && !zero.matches(el.attr("cellpadding")) else cellPadding
            for ((index, child) in children.withIndex()) {
                var childEdges = box.edges
                if (name == "tr" && children.size > 1) {
                    val first = if (box.rtl) RIGHT else LEFT
                    if (index != 0) childEdges = childEdges and first.inv()
                    if (index != children.lastIndex) childEdges = childEdges and first
                }
                visit(child, childEdges, box.rtl, depth + 1, padding)
            }
        }
        val root = body.parent() ?: return
        val rootBox = Box(BOTH, root.attr("dir").equals("rtl", true))
        for (rule in rules) if (root.`is`(rule.selector)) rootBox.apply(rule.css)
        visit(body, rootBox.edges, rootBox.rtl, 0, false)
        if (budget >= 0) for ((el, edges) in marks) el.attr("data-email-reader-text-edge",
            when (edges) { LEFT -> "left"; RIGHT -> "right"; else -> "both" })
    }
}
