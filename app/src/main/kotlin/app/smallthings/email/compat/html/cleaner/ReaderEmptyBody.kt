package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.DocumentType
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Worker evidence about the selected MIME body when its WebView still has zero height. */
enum class ReaderEmptyBody {
    UNKNOWN, EMPTY_PLAIN, EMPTY_HTML, REMOTE_IMAGES_ONLY, VISIBLE_PLAIN_TEXT;

    companion object {
        private fun whitespace(text: String): Boolean = text.all { it in " \t\r\n\u000c" }

        @JvmStatic
        fun classify(decoded: String, plain: Boolean): ReaderEmptyBody = classify(decoded, plain) { Jsoup.parse(decoded) }

        @JvmStatic
        fun classify(source: MessageHtmlSource): ReaderEmptyBody = classify(source.html, false) { source.document }

        private inline fun classify(decoded: String, plain: Boolean, parse: () -> Document): ReaderEmptyBody {
            if (decoded.length > 8192) return UNKNOWN
            if (whitespace(decoded)) return if (plain) EMPTY_PLAIN else EMPTY_HTML
            if (plain || !decoded.trimStart().startsWith("<")) return UNKNOWN
            val document = parse()
            // Authored styles, fallback text, local images and arbitrary markup retain normal body admission.
            var images = false
            val pending = ArrayDeque<Node>()
            pending.addLast(document)
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                when (node) {
                    is Document, is Comment, is DocumentType -> Unit
                    is TextNode -> if (!whitespace(node.wholeText)) return UNKNOWN
                    is Element -> when (node.normalName()) {
                        "html", "head", "body", "div", "span", "p" -> if (node.attributes().iterator().hasNext()) return UNKNOWN
                        "img" -> {
                            val src = node.attr("src")
                            if (node.attributes().any { it.key != "src" && it.key != "alt" } ||
                                node.attr("alt").isNotEmpty() ||
                                !(src.startsWith("https://", true) || src.startsWith("http://", true))) return UNKNOWN
                            images = true
                        }
                        else -> return UNKNOWN
                    }
                    else -> return UNKNOWN
                }
                for (child in node.childNodes()) pending.addLast(child)
            }
            return if (images) REMOTE_IMAGES_ONLY else EMPTY_HTML
        }
    }
}
