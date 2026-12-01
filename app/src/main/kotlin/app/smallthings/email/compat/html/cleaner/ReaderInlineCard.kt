package app.smallthings.email.compat.html.cleaner

import java.util.regex.PatternSyntaxException
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor

/** Admit a text-only inline card with a separate prose label and a fully inspected, narrow head stylesheet. */
internal object ReaderInlineCard {
    private val documentAttributes = setOf("class", "id", "lang", "dir")
    private val cardAttributes = documentAttributes + setOf("style", "align", "valign", "width", "height")
    private val textTags = setOf(
        "p", "span", "strong", "b", "em", "i", "small", "br", "code", "cite", "q", "s", "strike",
    )
    private const val CSS_CLASS = """[a-zA-Z][a-zA-Z0-9_-]{0,63}"""
    private const val CSS_SPACE = " \t\r\n\u000c"
    private const val MAX_CSS_CHARS = 2_048
    private const val MAX_NODES = 128
    private const val MAX_TEXT_CHARS = 8_192

    private class StylesheetPatterns {
        val border = Regex(
            """\.($CSS_CLASS)\s*\{\s*border\s*:\s*[0-9]{1,2}px\s+solid\s+#[a-f0-9]{3}(?:[a-f0-9]{3})?\s*;?\s*\}""",
            RegexOption.IGNORE_CASE,
        )
        val responsiveBlockSpacing = Regex(
            """@media\s+screen\s+and\s+\(\s*max-width\s*:\s*[0-9]{1,4}px\s*\)\s*\{\s*""" +
                """\.($CSS_CLASS)\s+p\s*\{\s*margin-block\s*:\s*[0-9]{1,3}px(?:\s+[0-9]{1,3}px)?\s*;?\s*\}\s*\}""",
            RegexOption.IGNORE_CASE,
        )
        val darkPaint = Regex(
            """@media\s*\(\s*prefers-color-scheme\s*:\s*dark\s*\)\s*\{\s*\.($CSS_CLASS)\s*\{([^{}]{1,256})\}\s*\}""",
            RegexOption.IGNORE_CASE,
        )
        val importance = Regex("""\s*!\s*important$""", RegexOption.IGNORE_CASE)
    }

    // A platform regex error must not leave the singleton in a failed class-initialization state.
    private val patterns = try {
        StylesheetPatterns()
    } catch (_: PatternSyntaxException) {
        null
    }

    fun mark(
        dirty: Document,
        body: Element,
        stylesheets: List<String>,
        displayBodyClasses: List<String>,
        markProse: (Element) -> Unit,
    ) {
        if (dirty.quirksMode() != Document.QuirksMode.noQuirks || body.childNodeSize() > 8) return
        // Compare the preserved doctype that the browser will parse. Its legacy modes can
        // match class names case-insensitively even when the sanitizer reports no quirks.
        val doctype = body.ownerDocument()?.documentType() ?: return
        if (!doctype.name().equals("html", ignoreCase = true) || doctype.publicId().isNotEmpty() ||
            doctype.systemId().isNotEmpty() || !doctype.outerHtml().equals("<!doctype html>", ignoreCase = true)
        ) return
        val root = body.parent() ?: return
        val senderRoot = dirty.head().parent() ?: return
        if (senderRoot.attributes().any { it.key !in documentAttributes } ||
            body.attributes().any { it.key !in documentAttributes } ||
            displayBodyClasses.size > 16 || displayBodyClasses.any { it.length > 128 || it.any(Char::isWhitespace) }
        ) return
        val children = body.children()
        if (children.size != 2 || body.textNodes().any { it.wholeText.length > 128 || !it.isBlank }) return
        val label = children[0].takeIf { it.normalName() == "div" || it.normalName() == "p" } ?: return
        val table = children[1].takeIf { it.normalName() == "table" } ?: return
        val elements = boundedElements(body) ?: return
        val rows = table.children().singleOrNull()?.takeIf { it.normalName() == "tbody" } ?: return
        val row = rows.children().firstOrNull()?.takeIf { it.normalName() == "tr" } ?: return
        val card = row.children().singleOrNull()?.takeIf { it.normalName() == "td" } ?: return
        if (!card.hasAttr("style") || card.attributes().any { it.key !in cardAttributes } ||
            elements.any { it !== card && it.hasAttr("style") }
        ) return

        val rules = parseStylesheets(stylesheets) ?: return
        val otherClasses = elements.asSequence().filter { it !== card }.flatMap { it.classNames().asSequence() }.toSet()
        val outsideCard = root.classNames() + otherClasses + displayBodyClasses
        // These are the only allowed layout rules. Their literal border and block margins
        // belong to the card. No accepted declaration changes the horizontal writing mode.
        val cardClasses = card.classNames()
        if (rules.cardLayout.any { it !in cardClasses || it in outsideCard }) return
        if (label.text().isNotBlank()) markProse(label)
        if (!ReaderWhitePaper.optsIntoDarkScheme(dirty)) return

        val cardElements = card.getAllElements()
        if (cardElements.any { element ->
                element !== card && (element.normalName() !in textTags ||
                    element.attributes().any { it.key !in documentAttributes })
            } || card.text().isBlank()
        ) return
        // App classes are appended after cleaning and can match author rules on the body.
        val paperClasses = root.classNames() + displayBodyClasses +
            card.parents().flatMap { it.classNames() } + cardElements.flatMap { it.classNames() }
        if (rules.darkPaint.none { it in paperClasses }) ReaderNeutralPaper.markInlineTextCell(card)
    }

    private fun boundedElements(body: Element): List<Element>? {
        val elements = mutableListOf<Element>()
        var nodes = 0
        var text = 0
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (++nodes > MAX_NODES) return FilterResult.STOP
                if (node is TextNode) {
                    text += node.wholeText.length
                    if (text > MAX_TEXT_CHARS) return FilterResult.STOP
                }
                if (node is Element) {
                    if (node.attr("class").length > 128) return FilterResult.STOP
                    elements.add(node)
                }
                return FilterResult.CONTINUE
            }
        }, body)
        return elements.takeIf { result == FilterResult.CONTINUE }
    }

    private class Rules {
        val cardLayout = mutableSetOf<String>()
        val darkPaint = mutableSetOf<String>()
    }

    private fun parseStylesheets(stylesheets: List<String>): Rules? {
        if (stylesheets.sumOf(String::length) > MAX_CSS_CHARS) return null
        val patterns = patterns ?: return null
        val rules = Rules()
        for (sheet in stylesheets) {
            if (sheet.any { it !in ' '..'~' && it !in CSS_SPACE }) return null
            var index = 0
            while (index < sheet.length) {
                if (sheet[index] in CSS_SPACE) {
                    index++
                    continue
                }
                val layout = patterns.border.matchAt(sheet, index) ?: patterns.responsiveBlockSpacing.matchAt(sheet, index)
                if (layout != null) {
                    rules.cardLayout.add(layout.groupValues[1])
                    index = layout.range.last + 1
                    continue
                }
                val paint = patterns.darkPaint.matchAt(sheet, index) ?: return null
                if (!isPaintOnly(paint.groupValues[2], patterns)) return null
                rules.darkPaint.add(paint.groupValues[1])
                index = paint.range.last + 1
            }
        }
        return rules
    }

    private fun isPaintOnly(source: String, patterns: StylesheetPatterns): Boolean = source.trim().removeSuffix(";").split(';').all {
        val name = it.substringBefore(':').trim().lowercase()
        val value = patterns.importance.replace(it.substringAfter(':').trim(), "")
        val background = when (name) {
            "background", "background-color" -> true
            "color" -> false
            else -> return@all false
        }
        ReaderNeutralPaper.isNeutralStylesheetColor(value, background) != null
    }
}
