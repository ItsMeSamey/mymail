package app.smallthings.email.legacy.message.signature

import java.util.regex.Pattern
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Tag
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor

class HtmlSignatureRemover {
    private fun stripSignatureInternal(content: String): String {
        val document = Jsoup.parse(content)

        val body = document.body()
        // jsoup removes descendants itself; removal of the traversal root
        // is reported to its caller. Preserve signature-only serialization.
        if (NodeTraversor.filter(StripSignatureFilter(), body) == FilterResult.REMOVE) body.remove()

        return toCompactString(document)
    }

    private fun toCompactString(document: Document): String {
        document.outputSettings()
            .prettyPrint(false)
            .indentAmount(0)

        return document.html()
    }

    private class StripSignatureFilter : NodeFilter {
        private var signatureFound = false
        private var signatureParentNode: Node? = null

        override fun head(node: Node, depth: Int): FilterResult {
            if (signatureFound) return FilterResult.REMOVE

            if (node.isBlockquote()) {
                return FilterResult.SKIP_ENTIRELY
            } else if (node.isSignatureDelimiter()) {
                val precedingLineBreak = node.lineBoundary(before = true)
                if (precedingLineBreak != null && node.lineBoundary(before = false) != null) {
                    signatureFound = true
                    signatureParentNode = node.parent()
                    precedingLineBreak.takeIf { it.isBR() }?.remove()

                    return FilterResult.REMOVE
                }
            }

            return FilterResult.CONTINUE
        }

        override fun tail(node: Node, depth: Int): FilterResult {
            if (signatureFound) {
                val signatureParentNode = this.signatureParentNode
                if (node == signatureParentNode) {
                    return if (signatureParentNode.isEmpty()) {
                        this.signatureParentNode = signatureParentNode.parent()
                        FilterResult.REMOVE
                    } else {
                        FilterResult.STOP
                    }
                }
            }

            return FilterResult.CONTINUE
        }

        private fun Node.isBlockquote(): Boolean {
            return this is Element && tag() == BLOCKQUOTE
        }

        private fun Node.isSignatureDelimiter(): Boolean {
            return this is TextNode && DASH_SIGNATURE_HTML.matcher(wholeText).matches()
        }

        // A delimiter may be wrapped in inline elements. Ascend only while
        // there is no sibling on the requested side; prose blocks the match.
        private fun Node.lineBoundary(before: Boolean): Node? {
            var node = this
            while (true) {
                val sibling = if (before) node.previousSibling() else node.nextSibling()
                if (sibling != null) return sibling.takeIf { it.isLineBreak() }
                node = node.parent() ?: return null
                if (node is Element && node.isBlock) return node
            }
        }

        private fun Node?.isBR() = this is Element && tag() == BR

        private fun Node?.isLineBreak() = isBR() || (this is Element && this.isBlock)

        private fun Node.isEmpty(): Boolean = childNodeSize() == 0
    }

    companion object {
        private val DASH_SIGNATURE_HTML = Pattern.compile("\\s*--[ \u00A0]\\s*")
        private val BLOCKQUOTE = Tag.valueOf("blockquote")
        private val BR = Tag.valueOf("br")

        @JvmStatic
        fun stripSignature(content: String): String {
            return HtmlSignatureRemover().stripSignatureInternal(content)
        }
    }
}
