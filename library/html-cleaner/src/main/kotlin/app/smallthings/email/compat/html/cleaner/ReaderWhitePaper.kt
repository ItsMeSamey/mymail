package app.smallthings.email.compat.html.cleaner

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor

/**
 * Recognize plain white text cells that can adopt the native dark reader palette.
 * The caller admits layout-only styles or one unqualified head stylesheet for the class proof.
 */
internal object ReaderWhitePaper {
    private const val PAPER_ATTRIBUTE = "data-email-reader-white-paper"
    private const val INK_ATTRIBUTE = "data-email-reader-ink"
    private const val MAX_HEAD_NODES = 64
    private const val MAX_PROOF_NODES = 2_048
    private const val MAX_PROOF_TEXT_CHARS = 8_192
    private const val MAX_INLINE_LENGTH = 64

    private val scheme = Regex("""(?:light\s+dark|dark\s+light)""", RegexOption.IGNORE_CASE)
    private val white = Regex("""(?:white|#fff(?:fff)?)""", RegexOption.IGNORE_CASE)
    private val whitePaint = Regex(
        """background(?:-color)?\s*:\s*(?:white|#fff(?:fff)?)\s*;?""",
        RegexOption.IGNORE_CASE,
    )
    private val structuralTags = setOf("body", "div", "table", "thead", "tbody", "tfoot", "tr", "td", "th")
    private val textTags = setOf("b", "strong", "i", "em", "span", "br", "small", "sub", "sup")
    private val commonAttributes = setOf("class", "id", "dir", "lang")
    private val structuralAttributes = commonAttributes + setOf(
        "align", "valign", "width", "height", "colspan", "rowspan", "cellpadding", "cellspacing", "border",
    )
    private val paperAttributes = structuralAttributes + setOf("style", "bgcolor", INK_ATTRIBUTE)

    fun mark(dirty: Document, cleanBody: Element, classCss: String? = null, allowCellGutter: Boolean = false) {
        val markPaint = optsIntoDarkScheme(dirty)
        val gutterRows = if (allowCellGutter) singleColumnRows(cleanBody) else null
        if (!markPaint && gutterRows == null) return
        // Root attributes are discarded by the sanitizer. A discarded sender root style
        // still makes this optional conversion ineligible.
        val root = dirty.selectFirst("html") ?: return
        if (!root.attributes().all { it.key in commonAttributes }) return
        val classes = if (classCss == null) null else {
            if (root.hasAttr("class") || dirty.quirksMode() != Document.QuirksMode.noQuirks) return
            ClassSheet.whiteCellClasses(classCss, keepGutterRules = gutterRows != null) ?: return
        }
        val proven = mutableListOf<CellProof>()
        val nodeLimit = if (classes == null) MAX_PROOF_NODES else 512
        var visited = 0
        var remainingText = MAX_PROOF_TEXT_CHARS
        var current: CellProof? = null
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (++visited > nodeLimit) return FilterResult.STOP
                val cell = current
                if (cell != null) {
                    if (!cell.safe) return FilterResult.SKIP_CHILDREN
                    when {
                        node is TextNode -> {
                            if (!cell.hasText) {
                                val text = node.wholeText
                                if (text.length > remainingText) return FilterResult.STOP
                                remainingText -= text.length
                                cell.hasText = text.codePoints().anyMatch {
                                    if (classes != null) Character.isLetterOrDigit(it) else !Character.isWhitespace(it) && !Character.isSpaceChar(it)
                                }
                            }
                        }
                        classes != null && node is Element && node.tagName() == "img" &&
                            cell.image == null && node.attr("src").let { it.length in 5..256 && it.startsWith("cid:", ignoreCase = true) } &&
                            node.attributes().all { it.key in ClassSheet.imageAttributes } -> cell.image = node
                        classes != null && node is Element && node.tagName() == "p" &&
                            node.attributes().isEmpty() -> Unit
                        node is Element && (classes == null || !node.hasAttr("class")) && node.tagName() in textTags &&
                            node.attributes().all { it.key in commonAttributes } -> Unit
                        else -> {
                            cell.safe = false
                            return FilterResult.SKIP_CHILDREN
                        }
                    }
                } else if (node is Element && (if (classes == null) isWhiteCell(node) else
                        node.tagName() in ClassSheet.cellTags && node.attr("class").let { it.length <= 64 && it in classes } &&
                            node.attributes().all { it.key in structuralAttributes })) {
                    if (classes?.get(node.className()) == ClassSheet.Rule.SENDER_PAINT) {
                        // Leave the paint traversal and its node budget unchanged for author overrides.
                        if (gutterRows != null && node.parent()?.parent() === gutterRows && hasBareTextParagraph(node)) {
                            proven.add(CellProof(node))
                        }
                        return FilterResult.SKIP_CHILDREN
                    }
                    current = CellProof(node)
                } else if (node !is Element || !isUnpaintedAncestor(node) || classes != null && node.hasAttr("class")) {
                    return FilterResult.SKIP_CHILDREN
                }
                return FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): FilterResult {
                val cell = current
                if (cell != null && cell.element === node) {
                    if (cell.safe && cell.hasText) proven.add(cell)
                    current = null
                }
                return FilterResult.CONTINUE
            }
        }, cleanBody)
        // Do not publish any optional paint markers from a partially inspected document.
        if (result == FilterResult.STOP) return
        // A different row can still widen this grid. Decline unknown subtrees or oversized artwork.
        val insetParagraphs = gutterRows != null && proven.count { cell ->
            val image = cell.image
            cell.element.parent()?.parent() === gutterRows && (image == null ||
                image.attr("width").let { it.length in 1..2 && (it.toIntOrNull() ?: 0) in 1..64 })
        } == gutterRows.childrenSize()
        for (cell in proven) {
            if (classes == null) {
                cell.element.attr(PAPER_ATTRIBUTE, "")
            } else {
                val rule = classes.getValue(cell.element.className())
                if (markPaint && rule.neutralPaper) {
                    cell.element.attr("data-email-reader-neutral", "paper")
                    cell.image?.attr("data-email-reader-neutral", "white-matte")
                }
                if (insetParagraphs && cell.element.parent()?.parent() === gutterRows &&
                    rule.unpadded && cell.image == null
                ) {
                    soleChild(cell.element, "p")?.attr("data-email-reader-prose", "")
                }
            }
        }
    }

    /** Only a full-width, single-column table can supply an unambiguous reading edge. */
    private fun singleColumnRows(body: Element): Element? {
        if (!body.attributes().all { it.key == "dir" || it.key == "lang" }) return null
        val table = soleChild(body, "table") ?: return null
        if (table.attr("width") != "100%" || table.attr("cellpadding") != "0" || table.attr("cellspacing") != "0" ||
            !table.attributes().all { it.key in tableGutterAttributes }
        ) return null
        val rows = soleChild(table, "tbody") ?: return null
        if (rows.attributes().size() != 0 || rows.childNodeSize() !in 1..64) return null
        for (i in 0 until rows.childNodeSize()) {
            val row = rows.childNode(i)
            if (row is TextNode && smallWhitespace(row)) continue
            if (row !is Element || row.tagName() != "tr" || row.attributes().size() != 0) return null
            val cell = soleChild(row, "td") ?: return null
            if (!cell.attributes().all { it.key == "class" || it.key == "dir" || it.key == "lang" }) return null
        }
        return rows
    }

    private val tableGutterAttributes = setOf("width", "cellpadding", "cellspacing", "dir", "lang")

    private fun soleChild(parent: Element, tag: String): Element? {
        if (parent.childNodeSize() !in 1..3) return null
        var match: Element? = null
        for (i in 0 until parent.childNodeSize()) {
            val node = parent.childNode(i)
            if (node is TextNode && smallWhitespace(node)) continue
            if (node !is Element || node.tagName() != tag || match != null) return null
            match = node
        }
        return match
    }

    private fun hasBareTextParagraph(cell: Element): Boolean {
        val paragraph = soleChild(cell, "p") ?: return false
        if (paragraph.attributes().size() != 0 || paragraph.childNodeSize() != 1) return false
        val text = (paragraph.childNode(0) as? TextNode)?.wholeText ?: return false
        return text.length <= 256 && text.any { it.isLetterOrDigit() }
    }

    private fun smallWhitespace(node: TextNode) = node.wholeText.length <= 128 && node.isBlank

    // Keep the optional class grammar off the ordinary text and layout-only initialization path.
    private object ClassSheet {
        val cellTags = setOf("td", "th")
        val imageAttributes = setOf("src", "alt", "width", "height")
        private val classRule = Regex("""\.([a-zA-Z][a-zA-Z0-9-]{0,63})\s*\{([^{}]{1,256})\}""")
        private val darkMedia = Regex("""@media\s*\(\s*prefers-color-scheme\s*:\s*dark\s*\)\s*\{""", RegexOption.IGNORE_CASE)
        private const val PADDING_LENGTH = """(?:0|[0-9]{1,3}px)"""
        private val padding = Regex(
            """($PADDING_LENGTH)(?:\s+($PADDING_LENGTH)(?:\s+$PADDING_LENGTH(?:\s+($PADDING_LENGTH))?)?)?""",
        )

        enum class Rule(val neutralPaper: Boolean, val unpadded: Boolean) {
            PAINT_ONLY(true, true), PADDED_PAPER(true, false), SENDER_PAINT(false, true), OTHER(false, false)
        }

        /** A dark override always owns paint. A paint-only override may retain the base gutter proof. */
        fun whiteCellClasses(css: String, keepGutterRules: Boolean): Map<String, Rule>? {
            if (css.length > 2048 || css.any { it !in ' '..'~' && it !in "\t\n\r\u000c" }) return null
            val source = css.trim()
            val names = mutableSetOf<String>()
            val paper = mutableMapOf<String, Rule>()
            var index = 0
            var inDarkMedia = false
            while (index < source.length) {
                if (source[index].isWhitespace()) {
                    index++
                    continue
                }
                if (source[index] == '@' && !inDarkMedia) {
                    val media = darkMedia.matchAt(source, index) ?: return null
                    inDarkMedia = true
                    index = media.range.last + 1
                    continue
                }
                if (inDarkMedia && source[index] == '}' && index == source.lastIndex) break
                val rule = classRule.matchAt(source, index) ?: return null
                val name = rule.groupValues[1]
                val kind = cellRule(rule.groupValues[2]) ?: return null
                if (inDarkMedia) {
                    val prior = paper.remove(name)
                    if (keepGutterRules && prior?.unpadded == true && kind.unpadded) paper[name] = Rule.SENDER_PAINT
                } else {
                    if (!names.add(name)) return null
                    if (kind.neutralPaper) paper[name] = kind
                }
                index = rule.range.last + 1
            }
            if (inDarkMedia && index == source.length) return null
            return paper.takeIf { it.isNotEmpty() }
        }

        /** Restrict the cascade to explicit solid paint and normal cell padding. */
        private fun cellRule(declarations: String): Rule? {
            var hasHorizontalPadding = false
            var whiteFill: Boolean? = null
            var neutralInk: Boolean? = null
            for (declaration in declarations.trim().removeSuffix(";").split(';')) {
                val colon = declaration.indexOf(':')
                if (colon < 1) return null
                val value = declaration.substring(colon + 1).trim()
                when (declaration.substring(0, colon).trim().lowercase()) {
                    "background", "background-color" -> {
                        if (whiteFill != null || ReaderNeutralPaper.isNeutralStylesheetColor(value, background = true) == null) return null
                        whiteFill = white.matches(value)
                    }
                    "color" -> {
                        if (neutralInk != null) return null
                        neutralInk = ReaderNeutralPaper.isNeutralStylesheetColor(value, background = false) ?: return null
                    }
                    "padding" -> {
                        val lengths = padding.matchEntire(value)?.groupValues ?: return null
                        val right = lengths[2].ifEmpty { lengths[1] }
                        val left = lengths[3].ifEmpty { right }
                        hasHorizontalPadding = hasHorizontalPadding || right.removeSuffix("px").toInt() != 0 ||
                            left.removeSuffix("px").toInt() != 0
                    }
                    else -> return null
                }
            }
            if (whiteFill != true || neutralInk != true) return if (hasHorizontalPadding) Rule.OTHER else Rule.SENDER_PAINT
            return if (hasHorizontalPadding) Rule.PADDED_PAPER else Rule.PAINT_ONLY
        }
    }

    fun optsIntoDarkScheme(document: Document): Boolean {
        val head = document.head()
        if (head.childNodeSize() > MAX_HEAD_NODES) return false
        var optedIn = false
        for (index in 0 until head.childNodeSize()) {
            val meta = head.childNode(index) as? Element ?: continue
            if (meta.tagName() != "meta" || !meta.attr("name").equals("color-scheme", ignoreCase = true)) continue
            if (!meta.attributes().all { it.key == "name" || it.key == "content" }) return false
            val value = meta.attr("content")
            if (optedIn || value.length > MAX_INLINE_LENGTH || !scheme.matches(value.trim())) return false
            optedIn = true
        }
        return optedIn
    }

    private fun isUnpaintedAncestor(node: Element): Boolean =
        node.tagName() in structuralTags && node.attributes().all { it.key in structuralAttributes } &&
            (!node.hasAttr("border") || node.attr("border") == "0")

    private fun isWhiteCell(node: Element): Boolean {
        if (node.tagName() != "td" && node.tagName() != "th") return false
        if (node.attr(INK_ATTRIBUTE) != "black" || !node.attributes().all { it.key in paperAttributes }) return false
        if (node.hasAttr("border") && node.attr("border") != "0") return false
        val hint = node.attr("bgcolor")
        if (node.hasAttr("bgcolor") && (hint.length > MAX_INLINE_LENGTH || !white.matches(hint.trim()))) return false
        val inline = node.attr("style")
        if (inline.length > MAX_INLINE_LENGTH) return false
        return if (inline.isBlank()) hint.isNotEmpty() else whitePaint.matches(inline.trim())
    }

    private class CellProof(val element: Element) {
        var image: Element? = null
        var safe = true
        var hasText = false
    }
}
