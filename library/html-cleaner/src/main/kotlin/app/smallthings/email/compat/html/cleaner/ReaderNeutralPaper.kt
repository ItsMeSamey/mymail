package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor

/** A bounded proof for neutral text on opaque paper. The caller proves that stylesheets cannot supply competing paint. */
internal object ReaderNeutralPaper {
    private val surfaces = setOf("body", "center", "div", "table", "thead", "tbody", "tfoot", "tr", "td", "th", "p", "blockquote")
    private val normalFlowTags = surfaces + setOf("a", "span", "b", "strong", "i", "em", "u", "s", "small", "br")
    private const val POSITIVE_LENGTH = """(?:0|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%))"""
    private val inset = Regex("""$POSITIVE_LENGTH(?:\s+$POSITIVE_LENGTH){0,3}""", RegexOption.IGNORE_CASE)
    private val layout = Regex(
        """(?:margin|padding)(?:-(?:top|right|bottom|left))?|(?:min-|max-)?(?:width|height)|""" +
            """font-family|font-size|font-weight|font-style|line-height|letter-spacing|text-align|""" +
            """text-decoration|vertical-align|border-spacing|border-collapse|table-layout|display""",
    )
    private val layoutValue = Regex("""[a-zA-Z0-9.,% '"-]+""")
    private val hex = Regex("""#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?""")
    private val rgb = Regex("""rgb\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*\)""", RegexOption.IGNORE_CASE)

    fun isNeutralStylesheetColor(value: String, background: Boolean): Boolean {
        val solid = color(value) ?: return false
        return if (background) isPaper(solid) else isInk(solid)
    }

    fun mark(body: Element, allowBackdrop: Boolean, neutralStylesheetCanvas: Boolean = false) {
        var backdropSafe = allowBackdrop
        var budget = 512
        val papers = ArrayDeque<Paper>()
        var linkDepth = -1
        var textBudget = 8192
        var keepOuterPaper = false
        val markers = mutableListOf<Pair<Element, String>>()
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (--budget < 0) return FilterResult.STOP
                val paper = papers.lastOrNull()
                if (node is TextNode && paper != null && !paper.hasText) {
                    val text = node.wholeText
                    // A long paragraph only needs one visible character to establish text content.
                    for (char in text) {
                        if (--textBudget < 0) return FilterResult.STOP
                        if (!char.isWhitespace()) {
                            paper.hasText = true
                            break
                        }
                    }
                }
                if (node !is Element) return FilterResult.CONTINUE
                val paint = paint(node, backdropSafe) ?: return FilterResult.STOP
                val tag = node.normalName()
                // A different painted layer can sit behind a cell, or another branch can overlap it.
                // Only a fully inspected document in ordinary flow can expose the native page.
                if (backdropSafe && (!paint.normalFlow || tag !in normalFlowTags ||
                        node.hasAttr("align") || node.hasAttr("rowspan") || node.hasAttr("colspan"))
                ) backdropSafe = false
                val background = paint.background ?: if (node === body && neutralStylesheetCanvas) 0xffffff else null
                val foreground = paint.foreground
                if (background != null && !isPaper(background)) {
                    // Independent opaque fill with explicit ink keeps its original colors.
                    backdropSafe = false
                    return if (paper == null || foreground != null) FilterResult.SKIP_CHILDREN else FilterResult.STOP
                }
                if (background != null && tag !in surfaces) return FilterResult.STOP
                if (background == null && paper == null && foreground != null && !isInk(foreground)) {
                    // A descendant panel may inherit this sender ink even when it declares its own fill.
                    backdropSafe = false
                    return FilterResult.SKIP_CHILDREN
                }
                if (background != null) {
                    if (paper == null) keepOuterPaper = false
                    papers.addLast(Paper(depth, markers.size))
                }
                if (papers.isEmpty()) {
                    // Link colors also inherit into nested surfaces.
                    if (tag == "a" && node.hasAttr("href")) {
                        backdropSafe = false
                        return FilterResult.SKIP_CHILDREN
                    }
                    return FilterResult.CONTINUE
                }
                if (tag == "img") papers.last().hasImage = true
                if (tag == "a" && node.hasAttr("href")) linkDepth = depth
                if (foreground != null && linkDepth < 0 && !isInk(foreground)) return FilterResult.STOP
                val role = when {
                    background != null && linkDepth >= 0 -> return FilterResult.STOP
                    background != null && node === body -> "canvas"
                    background != null -> "paper"
                    // A quirks-mode table can reset inherited ink to the document text color.
                    linkDepth >= 0 && (depth == linkDepth || foreground != null || tag == "table") -> "link"
                    foreground != null || tag == "table" -> "ink"
                    else -> null
                }
                if (role != null) markers.add(node to role)
                return FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): FilterResult {
                val paper = papers.lastOrNull()
                if (paper != null && depth == paper.depth) {
                    papers.removeLast()
                    val parent = papers.lastOrNull()
                    if (parent != null) {
                        parent.hasText = parent.hasText || paper.hasText
                        parent.hasImage = parent.hasImage || paper.hasImage
                        // A nested image-only matte owns its fill and the inherited ink of its
                        // linked image/alt text. Keep the entire enclosing paper in that case.
                        if (paper.hasImage && !paper.hasText) keepOuterPaper = true
                    }
                    if (parent == null && (!paper.hasText || keepOuterPaper)) {
                        markers.subList(paper.markerStart, markers.size).clear()
                    }
                }
                if (depth == linkDepth) linkDepth = -1
                return FilterResult.CONTINUE
            }
        }, body)
        if (result == FilterResult.STOP) return
        for ((element, role) in markers) {
            val surface = if (role == "paper" && backdropSafe) "backdrop" else role
            element.attr("data-email-reader-neutral", surface)
        }
    }

    private class Paper(val depth: Int, val markerStart: Int) {
        var hasText = false
        var hasImage = false
    }

    private data class Paint(val background: Int?, val foreground: Int?, val normalFlow: Boolean)

    private fun paint(node: Element, checkNormalFlow: Boolean): Paint? {
        if (node.hasAttr("background")) return null
        var background = if (node.hasAttr("bgcolor")) color(node.attr("bgcolor")) ?: return null else null
        val ink = if (node.normalName() == "body") "text" else "color"
        var foreground = if (node.hasAttr(ink)) color(node.attr(ink)) ?: return null else null
        val inline = node.attr("style")
        if (inline.length > 512) return null
        if (inline.isEmpty()) return Paint(background, foreground, normalFlow = true)
        var normalFlow = checkNormalFlow
        for (declaration in inline.split(';')) {
            if (declaration.isBlank()) continue
            val colon = declaration.indexOf(':')
            if (colon < 1) return null
            val property = declaration.substring(0, colon).trim().lowercase()
            val value = declaration.substring(colon + 1).trim()
            when (property) {
                "background", "background-color" -> background = color(value) ?: return null
                "color" -> foreground = color(value) ?: return null
                else -> {
                    if (!layout.matches(property) || !layoutValue.matches(value)) return null
                    // Fixed heights, display changes, negative margins and compressed text can overlap
                    // a sibling even though none of these declarations specifies another color.
                    if (normalFlow && (!property.startsWith("padding") || !inset.matches(value))) normalFlow = false
                }
            }
        }
        return Paint(background, foreground, normalFlow)
    }

    private fun color(raw: String): Int? {
        if (raw.length > 40) return null
        val value = raw.trim()
        if (value.equals("white", true)) return 0xffffff
        if (value.equals("black", true)) return 0
        if (hex.matches(value)) {
            val digits = value.drop(1)
            return (if (digits.length == 3) digits.map { "$it$it" }.joinToString("") else digits).toInt(16)
        }
        val match = rgb.matchEntire(value) ?: return null
        val channels = match.groupValues.drop(1).map(String::toInt)
        if (channels.any { it > 255 }) return null
        return (channels[0] shl 16) or (channels[1] shl 8) or channels[2]
    }

    private fun isPaper(color: Int) = neutral(color, 240, 255, 10)

    private fun isInk(color: Int) = neutral(color, 0, 120, 18)

    private fun neutral(color: Int, low: Int, high: Int, maxSpread: Int): Boolean {
        val r = color shr 16
        val g = color shr 8 and 255
        val b = color and 255
        return minOf(r, g, b) >= low && maxOf(r, g, b) <= high && maxOf(r, g, b) - minOf(r, g, b) <= maxSpread
    }
}
