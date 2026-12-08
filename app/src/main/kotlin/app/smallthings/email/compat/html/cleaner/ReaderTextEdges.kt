package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.select.Evaluator
import org.jsoup.select.Selector

/** Finds text boxes that reach a physical page edge. Artwork and sender-inset content keep their box. */
internal object ReaderTextEdges {
    private const val GUTTER = "var(--smallthings-email-text-edge-gutter, 0px)"
    private const val LEFT = 1
    private const val RIGHT = 2
    private const val BOTH = LEFT or RIGHT
    private val spaces = Regex("""\s+""")
    private val zero = Regex("""0+(?:\.0+)?(?:px|em|rem|%)?""")
    private val selector = Regex("""(?:[\w*-]+)?(?:[.#][\w-]+)*""")
    private val blocks = setOf("body", "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "td", "th", "blockquote")
    private val inline = setOf("a", "b", "br", "cite", "code", "em", "font", "i", "kbd", "q", "s", "small", "span", "strong", "sub", "sup", "u")
    private val containers = setOf("table", "tbody", "thead", "tfoot", "tr", "section", "article")
    private val geometry = Regex("""(?:^|;)\s*(?:padding|margin|border|width|inline-size|max-|min-|inset|float|display|position|direction|writing-mode|transform|text-indent|all\s*:|align-|justify-|grid|column|flex|gap|box-shadow)""", RegexOption.IGNORE_CASE)
    private data class Property(val key: String, val value: String)
    private data class Rule(val selector: Evaluator, val properties: List<Property>, val conditional: Boolean, val importantPadding: Boolean)

    private fun properties(css: String): List<Property> {
        if (css.isBlank()) return emptyList()
        val imagePaint = css.contains("url(", true) || css.contains("gradient(", true)
        if (!imagePaint && !geometry.containsMatchIn(css)) return emptyList()
        return css.split(';').mapNotNull { part ->
            val key = part.substringBefore(':').trim().lowercase()
            val image = imagePaint && (key == "background" || key == "background-image")
            if (key.isEmpty() || !image && !geometry.containsMatchIn("$key:")) return@mapNotNull null
            Property(key, part.substringAfter(':', "").substringBefore('!').trim().lowercase())
        }
    }

    private fun rules(sources: List<String>): List<Rule>? {
        val rules = mutableListOf<Rule>()
        fun read(source: String, conditional: Boolean): Boolean {
            if ("/*" in source || '\\' in source) return false
            var offset = 0
            while (offset < source.length) {
                val open = source.indexOf('{', offset)
                if (open < 0) return source.substring(offset).isBlank()
                val header = source.substring(offset, open).trim()
                var close = source.indexOf('}', open + 1)
                if (close < 0) return false
                if (header.startsWith("@media ", true) || header.startsWith("@media(", true)) {
                    if (conditional) return false
                    var inner = source.indexOf('{', open + 1)
                    while (inner in (open + 1)..close) {
                        inner = source.indexOf('{', inner + 1)
                        close = source.indexOf('}', close + 1)
                        if (close < 0) return false
                    }
                    if (!read(source.substring(open + 1, close), true)) return false
                } else {
                    val css = source.substring(open + 1, close)
                    if ('{' in css || '}' in header || header.startsWith('@')) return false
                    val properties = properties(css)
                    if (properties.isNotEmpty()) {
                        for (raw in header.split(',')) {
                            val name = raw.trim()
                            if (name.isEmpty() || name.length > 96 || !selector.matches(name) || rules.size >= 32) return false
                            rules += Rule(Selector.evaluatorOf(name), properties, conditional, '!' in css && css.contains("padding", true))
                        }
                    }
                }
                offset = close + 1
            }
            return true
        }
        if (!sources.all { read(it, false) }) return null
        return rules
    }

    private class Box(var edges: Int, var rtl: Boolean) {
        var fullWidth = false
        var authoredMargins = 0
        fun apply(rule: Rule) {
            val knownWidth = fullWidth
            val knownMargins = authoredMargins
            val knownDirection = rtl
            apply(rule.properties)
            if (rule.conditional) {
                fullWidth = knownWidth
                authoredMargins = knownMargins
                if (rtl != knownDirection) edges = 0
                rtl = knownDirection
            }
        }

        fun apply(properties: List<Property>) {
            for ((key, value) in properties) {
                if (key == "width" || key == "inline-size") {
                    if (value == "100%") fullWidth = true else edges = 0
                } else if (key == "direction") {
                    if (value == "ltr" || value == "rtl") rtl = value == "rtl" else edges = 0
                }
            }
            for ((key, value) in properties) {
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
                        key == "border-spacing" && value == "0px 0px") 0 else BOTH
                }
                edges = edges and mask.inv()
            }
        }
    }

    /** JSoup inserts row groups. Only outer columns touch the viewport, including across row spans. */
    private fun exteriorCells(table: Element, rtl: Boolean): Map<Element, Int>? {
        val cells = mutableMapOf<Element, IntRange>()
        var columns = 0
        var inspected = 0
        for (group in table.children()) {
            if (group.normalName() !in setOf("tbody", "thead", "tfoot")) return null
            val occupiedUntil = IntArray(32)
            for ((rowIndex, row) in group.children().withIndex()) {
                if (row.normalName() != "tr" || ++inspected > 192) return null
                var column = 0
                for (cell in row.children()) {
                    if (++inspected > 192 || cell.normalName() !in setOf("td", "th")) return null
                    while (column < occupiedUntil.size && occupiedUntil[column] > rowIndex) column++
                    val span = if (cell.hasAttr("colspan")) cell.attr("colspan").toIntOrNull() ?: return null else 1
                    val rows = if (cell.hasAttr("rowspan")) cell.attr("rowspan").toIntOrNull() ?: return null else 1
                    if (span !in 1..(occupiedUntil.size - column) || rows !in 0..65534) return null
                    val range = column until column + span
                    for (slot in range) {
                        if (occupiedUntil[slot] > rowIndex) return null
                        occupiedUntil[slot] = if (rows == 0) Int.MAX_VALUE else rowIndex + rows
                    }
                    cells[cell] = range
                    column += span
                    columns = maxOf(columns, column)
                }
            }
        }
        val first = if (rtl) RIGHT else LEFT
        return cells.mapValues { (_, range) ->
            (if (range.first == 0) first else 0) or (if (range.last == columns - 1) BOTH xor first else 0)
        }
    }

    fun mark(body: Element, sources: List<String>, displayClasses: List<String>) {
        if (body.hasAttr("data-email-reader-prose")) return
        val rules = rules(sources) ?: return
        val renderedBody = if (rules.isEmpty() || displayClasses.isEmpty()) body else body.shallowClone().apply {
            displayClasses.forEach(::addClass)
        }
        val unstyled = sources.all { it.isBlank() }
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
                            if (unstyled && (el.normalName() == "td" || el.normalName() == "th") && child.normalName() == "span" &&
                                child.childNodeSize() == 0 && child.attributes().size() == 0
                            ) {
                                // This empty editor span supplies no text. Charge its normal traversal visit.
                                if (depth + 1 > 24 || --budget < 0) return false
                            } else {
                                if (!isTextRun(child, depth + 1)) return false
                                text = true
                            }
                        }
                    }
                }
            }
            return text
        }
        fun visit(el: Element, edges: Int, rtl: Boolean, depth: Int, cellEdges: Map<Element, Int>) {
            if (edges == 0 || depth > 24 || --budget < 0 || el.hasAttr("data-email-reader-prose")) return
            val name = el.normalName()
            if (name !in blocks && name !in containers) return
            val exposed = if (name == "td" || name == "th") edges and (cellEdges[el] ?: 0) else edges
            if (exposed == 0) return
            val elementRtl = when (el.attr("dir").lowercase()) {
                "auto" -> return
                "ltr" -> false
                "rtl" -> true
                else -> rtl
            }
            val box = Box(exposed, elementRtl)
            if (el.hasAttr("width")) {
                if (el.attr("width") == "100%") box.fullWidth = true else return
            }
            if (el.hasAttr("marginwidth") && !zero.matches(el.attr("marginwidth"))) return
            if (el.hasAttr("leftmargin") && !zero.matches(el.attr("leftmargin"))) box.edges = box.edges and LEFT.inv()
            if (el.hasAttr("rightmargin") && !zero.matches(el.attr("rightmargin"))) box.edges = box.edges and RIGHT.inv()
            val selectorTarget = if (el === body) renderedBody else el
            for (rule in rules) if (selectorTarget.`is`(rule.selector)) box.apply(rule)
            box.apply(properties(el.attr("style")))
            if (name == "blockquote") box.edges = box.edges and box.authoredMargins
            if (box.edges == 0 || name == "table" && (!box.fullWidth ||
                    listOf("cellspacing", "border").any { el.hasAttr(it) && !zero.matches(el.attr(it)) })) return
            val children = el.children()
            if (children.size > budget) { budget = -1; return }
            if (name in blocks && children.all { it.normalName() in inline } && isTextRun(el, depth)) {
                marks.add(el to box.edges)
                return
            }
            val nextCells = if (name == "table") {
                if (el.hasAttr("cellpadding") && !zero.matches(el.attr("cellpadding"))) return
                exteriorCells(el, box.rtl) ?: return
            } else cellEdges
            for (child in children) visit(child, box.edges, box.rtl, depth + 1, nextCells)
        }
        val root = body.parent() ?: return
        val rootBox = Box(BOTH, root.attr("dir").equals("rtl", true))
        for (rule in rules) if (root.`is`(rule.selector)) rootBox.apply(rule)
        visit(body, rootBox.edges, rootBox.rtl, 0, emptyMap())
        if (budget < 0) return
        val important = rules.filter { it.importantPadding }
        for ((el, edges) in marks) {
            el.attr("data-email-reader-text-edge", when (edges) { LEFT -> "left"; RIGHT -> "right"; else -> "both" })
            val css = el.attr("style")
            if (!('!' in css && css.contains("padding", true)) &&
                important.none { (if (el === body) renderedBody else el).`is`(it.selector) }) continue
            // An authored !important zero reset can win even against a reader stylesheet.
            // Use the reader-only gutter on proven flush sides and retain the sender's other side.
            el.attr("style", buildString {
                append(css.trimEnd().trimEnd(';'))
                if (edges and LEFT != 0) append(";padding-left:").append(GUTTER).append("!important")
                if (edges and RIGHT != 0) append(";padding-right:").append(GUTTER).append("!important")
            })
        }
    }
}
