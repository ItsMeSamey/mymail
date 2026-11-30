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
    private const val MAX_INLINE_STYLE_CHARS = 512
    // Only CSS whitespace is accepted. The caller checks ASCII before case folding.
    private const val CSS_SPACE = """[ \t\r\n\f]*"""
    private val transparentWrapperStyle =
        Regex("""${CSS_SPACE}background(?:-color)?${CSS_SPACE}:${CSS_SPACE}transparent${CSS_SPACE};?${CSS_SPACE}""", RegexOption.IGNORE_CASE)

    private val inset = Regex("""$POSITIVE_LENGTH(?:\s+$POSITIVE_LENGTH){0,3}""", RegexOption.IGNORE_CASE)
    private val layout = Regex(
        """(?:margin|padding)(?:-(?:top|right|bottom|left))?|(?:min-|max-)?(?:width|height)|""" +
            """font-family|font-size|font-weight|font-style|line-height|letter-spacing|text-align|""" +
            """text-decoration|vertical-align|border-spacing|border-collapse|table-layout|display""",
    )
    private val layoutValue = Regex("""[a-zA-Z0-9.,% '"-]+""")
    private val hex = Regex("""#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?""")
    private val rgb = Regex("""rgb\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*\)""", RegexOption.IGNORE_CASE)

    fun isNeutralStylesheetColor(value: String, background: Boolean): Boolean? {
        val solid = color(value) ?: return null
        return if (background) isPaper(solid) else isInk(solid)
    }

    /** The caller has proved that the cell contains only text and has no competing sender paint. */
    fun markInlineTextCell(cell: Element) {
        val inline = cell.attr("style")
        // Kotlin's trim accepts characters such as NBSP that CSS treats as part of a token.
        if (inline.length > MAX_INLINE_STYLE_CHARS || inline.any { it !in ' '..'~' && it !in "\t\r\n\u000c" }) return
        val paper = paint(cell, checkNormalFlow = true, inline = inline) ?: return
        if (paper.normalFlow && paper.background?.let(::isPaper) == true && paper.foreground?.let(::isInk) == true) {
            cell.attr("data-email-reader-neutral", "paper")
        }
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

    private val simpleAttributes = setOf("id", "dir", "lang")
    private val simpleTags = setOf("p", "div", "span", "b", "strong", "em", "i", "small", "br", "a")
    private val classRule = Regex("""\s*\.([a-zA-Z][a-zA-Z0-9_-]{0,63})\s*\{([^{}]+)\}\s*""")
    private val accentDeclaration = Regex("""\s*color\s*:\s*([^;]+?)\s*;?\s*""", RegexOption.IGNORE_CASE)

    /** Prove a text-only surface. Every marker is deferred until the complete shape is known. */
    fun markSimpleProse(body: Element, css: String?, onProvenSurface: (Element, String) -> Unit) {
        val surface: Element
        val declarations: String
        if (css == null) {
            surface = body
            if (body.attributes().any { it.key !in simpleAttributes && it.key != "style" }) return
            declarations = body.attr("style")
        } else {
            if (css.length > 512 || body.childNodeSize() > 16 || body.attributes().any { it.key !in simpleAttributes }) return
            val rule = classRule.matchEntire(css) ?: return
            surface = body.children().singleOrNull() ?: return
            if (surface.normalName() != "div" || surface.attr("class") != rule.groupValues[1] ||
                surface.attributes().any { it.key !in simpleAttributes && it.key != "class" } ||
                body.childNodes().any { it !== surface && (it !is TextNode || it.wholeText.length > 64 || !it.isBlank) }
            ) return
            declarations = rule.groupValues[2]
        }
        val paper = paint(surface, checkNormalFlow = true, inline = declarations) ?: return
        if (!paper.normalFlow || paper.background?.let(::isPaper) != true || paper.foreground?.let(::isInk) != true) return

        val accents = mutableMapOf<Element, Int>()
        val links = mutableListOf<Element>()
        var hasPlainText = false
        var remaining = 64
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (--remaining < 0) return FilterResult.STOP
                if (node === surface) return FilterResult.CONTINUE
                if (node is TextNode) {
                    if (!hasPlainText && (node.parent() as? Element)?.let(accents::containsKey) != true) {
                        val text = node.wholeText
                        hasPlainText = (0 until minOf(text.length, 64)).any { !text[it].isWhitespace() }
                    }
                    return FilterResult.CONTINUE
                }
                if (node !is Element || node.normalName() !in simpleTags) return FilterResult.STOP
                val link = node.normalName() == "a" && node.hasAttr("href")
                if (node.attributes().any { it.key !in simpleAttributes && it.key != "style" && !(link && it.key == "href") }) {
                    return FilterResult.STOP
                }
                if (node.hasAttr("style")) {
                    val inline = node.attr("style")
                    if (inline.length > 80 || node.normalName() != "span" && !link ||
                        node.childNodeSize() != 1 || node.childNode(0) !is TextNode
                    ) return FilterResult.STOP
                    val declaration = accentDeclaration.matchEntire(inline) ?: return FilterResult.STOP
                    val ink = color(declaration.groupValues[1]) ?: return FilterResult.STOP
                    if (neutral(ink, 0, 255, 18)) return FilterResult.STOP
                    accents[node] = ink
                } else if (link) {
                    links.add(node)
                }
                return FilterResult.CONTINUE
            }
        }, surface)
        if (result == FilterResult.STOP || !hasPlainText) return

        // The display processor may append a body class after cleaning. Keep the proven
        // empty outer body transparent even if that class matches the sole sender rule.
        // A fully proven text-only root can share the light page without changing sender ink.
        body.attr("data-email-reader-light-paper", "")
        if (surface !== body) surface.attr("data-email-reader-light-paper", "")
        body.attr("data-email-reader-neutral", "canvas")
        if (surface !== body) surface.attr("data-email-reader-neutral", "backdrop")
        onProvenSurface(surface, declarations)
        for (link in links) link.attr("data-email-reader-neutral", "link")
        for ((span, ink) in accents) {
            val original = span.attr("style").trimEnd().removeSuffix(";")
            val rgb = ink.toString(16).padStart(6, '0')
            span.attr("style", "$original; --smallthings-email-reader-accent: #$rgb")
            span.attr("data-email-reader-neutral", "accent")
        }
    }

    private class Paper(val depth: Int, val markerStart: Int) {
        var hasText = false
        var hasImage = false
    }

    private data class Paint(val background: Int?, val foreground: Int?, val normalFlow: Boolean)

    private fun paint(node: Element, checkNormalFlow: Boolean, inline: String = node.attr("style")): Paint? {
        if (node.hasAttr("background")) return null
        var background = if (node.hasAttr("bgcolor")) color(node.attr("bgcolor")) ?: return null else null
        val ink = if (node.normalName() == "body") "text" else "color"
        var foreground = if (node.hasAttr(ink)) color(node.attr(ink)) ?: return null else null
        if (inline.length > MAX_INLINE_STYLE_CHARS) return null
        if (inline.isEmpty()) return Paint(background, foreground, normalFlow = true)
        // A lone transparent fill on an otherwise unpainted wrapper adds no layer.
        if (checkNormalFlow && node.normalName() == "div" && inline.all { it.code < 128 } && transparentWrapperStyle.matches(inline) &&
            node.attributes().all { it.key == "style" || it.key in simpleAttributes }
        ) return Paint(null, null, normalFlow = true)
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
