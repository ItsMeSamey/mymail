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
 * The caller must already have established that sender stylesheets contain only layout rules.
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

    fun mark(dirty: Document, cleanBody: Element) {
        if (!optsIntoDarkScheme(dirty)) return
        // Root attributes are discarded by the sanitizer. A discarded sender root style
        // still makes this optional conversion ineligible.
        val root = dirty.selectFirst("html") ?: return
        if (!root.attributes().all { it.key in commonAttributes }) return
        val proven = mutableListOf<Element>()
        var visited = 0
        var remainingText = MAX_PROOF_TEXT_CHARS
        var current: CellProof? = null
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (++visited > MAX_PROOF_NODES) return FilterResult.STOP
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
                                    !Character.isWhitespace(it) && !Character.isSpaceChar(it)
                                }
                            }
                        }
                        node is Element && node.tagName() in textTags &&
                            node.attributes().all { it.key in commonAttributes } -> Unit
                        else -> {
                            cell.safe = false
                            return FilterResult.SKIP_CHILDREN
                        }
                    }
                } else if (node is Element && isWhiteCell(node)) {
                    current = CellProof(node)
                } else if (node !is Element || !isUnpaintedAncestor(node)) {
                    return FilterResult.SKIP_CHILDREN
                }
                return FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): FilterResult {
                val cell = current
                if (cell != null && cell.element === node) {
                    if (cell.safe && cell.hasText) proven.add(cell.element)
                    current = null
                }
                return FilterResult.CONTINUE
            }
        }, cleanBody)
        // Do not publish any optional paint markers from a partially inspected document.
        if (result != FilterResult.STOP) proven.forEach { it.attr(PAPER_ATTRIBUTE, "") }
    }

    private fun optsIntoDarkScheme(document: Document): Boolean {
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
        var safe = true
        var hasText = false
    }
}
