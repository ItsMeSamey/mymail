package app.smallthings.email.legacy.view

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import org.jsoup.parser.Parser
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

/** An offline text representation of the already-selected, decoded message body. */
internal object ReadableMessage {
    fun prepare(source: String, checkActive: () -> Unit, onLink: (String) -> Unit): CharSequence {
        val input = object : java.io.StringReader(source) {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                checkActive()
                return super.read(buffer, offset, length)
            }
        }
        val document = input.use { Parser.htmlParser().parseInput(it, "") }
        checkActive()
        AuthoredTextContrast.removeInvisibleContent(document)
        checkActive()
        val body = document.body()

        val output = SpannableStringBuilder()
        var anchorStart = -1
        var preformatted = 0
        var hiddenDepth = -1
        fun line() {
            if (output.isNotEmpty() && output.last() != '\n') output.append('\n')
        }
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                checkActive()
                if (hiddenDepth >= 0) return
                if (node is Element && node.normalName() in hiddenElements) {
                    hiddenDepth = depth
                    return
                }
                if (node is TextNode) {
                    val text = if (preformatted > 0) node.wholeText else node.text()
                    output.append(if (preformatted == 0 && output.lastOrNull()?.isWhitespace() != false) text.trimStart() else text)
                    return
                }
                if (node !is Element) return
                if (node.isBlock || node.normalName() == "br") line()
                when (node.normalName()) {
                    "pre" -> preformatted++
                    "li" -> output.append("• ")
                    "img" -> output.append(node.attr("alt"))
                    "a" -> anchorStart = output.length
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (hiddenDepth >= 0) {
                    if (hiddenDepth == depth) hiddenDepth = -1
                    return
                }
                if (node !is Element) return
                when (node.normalName()) {
                    "pre" -> preformatted--
                    "a" -> {
                        val href = node.attr("href")
                        val scheme = href.substringBefore(':', "").lowercase()
                        if (anchorStart >= 0 && scheme in supportedSchemes && href.none(Char::isISOControl)) {
                            if (anchorStart == output.length) output.append(href)
                            output.setSpan(object : ClickableSpan() {
                                override fun onClick(widget: View) = onLink(href)
                            }, anchorStart, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        anchorStart = -1
                    }
                }
                if (node.isBlock) line()
            }
        }, body)
        while (output.isNotEmpty() && output.last() == '\n') output.delete(output.length - 1, output.length)
        return output
    }

    private val hiddenElements = setOf("script", "style", "template")
    private val supportedSchemes = setOf("https", "http", "mailto", "tel")
}
