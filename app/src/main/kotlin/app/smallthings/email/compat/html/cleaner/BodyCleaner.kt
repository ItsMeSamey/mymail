package app.smallthings.email.compat.html.cleaner

import java.util.regex.PatternSyntaxException
import kotlin.math.pow
import org.jsoup.nodes.Attribute
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import org.jsoup.select.Selector
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

internal class BodyCleaner {
    private val cleaner: Cleaner
    private val allowedBodyAttributes = setOf(
        "id", "class", "dir", "lang", "style",
        "alink", "background", "bgcolor", "link", "text", "vlink",
        "marginwidth", "leftmargin", "rightmargin",
    )

    init {
        val allowList = Safelist.relaxed()
            .addTags(
                "font",
                "hr",
                "ins",
                "del",
                "center",
                "map",
                "area",
                "title",
                "tt",
                "kbd",
                "samp",
                "var",
                "style",
                "s",
            )
            .addAttributes("font", "color", "face", "size")
            .addAttributes("a", "name")
            .addAttributes("div", "align")
            .addAttributes(
                "table",
                "align",
                "background",
                "bgcolor",
                "border",
                "cellpadding",
                "cellspacing",
                "width",
            )
            .addAttributes("tr", "align", "background", "bgcolor", "valign")
            .addAttributes(
                "th",
                "align", "background", "bgcolor", "colspan", "headers", "height", "nowrap", "rowspan", "scope",
                "sorted", "valign", "width",
            )
            .addAttributes(
                "td",
                "align", "background", "bgcolor", "colspan", "headers", "height", "nowrap", "rowspan", "scope",
                "valign", "width",
            )
            .addAttributes("map", "name")
            .addAttributes("area", "shape", "coords", "href", "alt")
            .addProtocols("area", "href", "http", "https")
            .addAttributes("img", "usemap")
            .addAttributes(":all", "class", "style", "id", "dir", "hidden")
            .addProtocols("img", "src", "http", "https", "cid", "data")
            // Allow all URI schemes in links
            .removeProtocols("a", "href", "ftp", "http", "https", "mailto")

        cleaner = Cleaner(allowList)
    }

    fun clean(dirtyDocument: Document, identifyReaderProse: Boolean, displayBodyClasses: List<String>): Document {
        val stylesheets = dirtyDocument.getElementsByTag("style")
        // Head styles are copied separately. Only a stylesheet outside the head can survive inside a body link.
        val head = dirtyDocument.head()
        val hasBodyStyles = stylesheets.any { it.parent() !== head }
        return cleanWithReaderFormatting(dirtyDocument, hasBodyStyles) { cleaned ->
            annotateReaderBody(dirtyDocument, cleaned, stylesheets, identifyReaderProse, displayBodyClasses)
        }
    }

    internal inline fun cleanWithReaderFormatting(
        dirtyDocument: Document,
        hasStylesheets: Boolean,
        annotate: (Document) -> Unit,
    ): Document {
        val safe = sanitizeBody(dirtyDocument, hasStylesheets)
        // A rejected optional CSS rule can leave partial annotations. Reapply the same safelist on failure.
        try {
            annotate(safe)
        } catch (_: PatternSyntaxException) {
            return sanitizeBody(dirtyDocument, hasStylesheets)
        } catch (_: Selector.SelectorParseException) {
            return sanitizeBody(dirtyDocument, hasStylesheets)
        }
        return safe
    }

    private fun sanitizeBody(dirtyDocument: Document, hasStylesheets: Boolean): Document {
        val cleanedDocument = cleaner.clean(dirtyDocument)
        copyDocumentType(dirtyDocument, cleanedDocument)
        val rootClass = dirtyDocument.head().parent()?.attr("class").orEmpty()
        if (rootClass.isNotEmpty() && rootClass.length < HtmlProcessor.MAX_ROOT_CLASS_ATTRIBUTE_LENGTH &&
            rootClass.isNotBlank() && Attribute("class", rootClass).html().length <= HtmlProcessor.MAX_ROOT_CLASS_ATTRIBUTE_LENGTH
        ) {
            cleanedDocument.head().parent()?.attr("class", rootClass)
        }
        copyBodyAttributes(dirtyDocument, cleanedDocument)
        if (hasStylesheets) {
            moveStyleTagsOutOfAnchors(cleanedDocument)
        }
        return cleanedDocument
    }

    private fun annotateReaderBody(
        dirtyDocument: Document,
        cleanedDocument: Document,
        stylesheets: List<Element>,
        identifyReaderProse: Boolean,
        displayBodyClasses: List<String>,
    ) {
        val sources = boundedStylesheets(stylesheets) ?: return
        // The implicit contrast treatment needs a stronger guarantee than prose layout.
        val layoutOnly = sources.all(::isLayoutOnlyStylesheet)
        // Empty editor-generated styles can also accompany a body reset.
        val plainHeadStyles = stylesheets.all { it.parent() === dirtyDocument.head() && it.attributes().size() == 0 }
        val emptyHeadStyles = plainHeadStyles && sources.all { it.isBlank() }
        val hasBodyResetStylesheet = identifyReaderProse && layoutOnly && plainHeadStyles && !emptyHeadStyles &&
            stylesheets.indices.all { sources[it].isBlank() || isZeroBodyResetStylesheet(stylesheets[it]) }
        val proseLayoutAvailable = stylesheets.isEmpty() || emptyHeadStyles || hasBodyResetStylesheet
        val body = cleanedDocument.body()
        val canUseProseGutter = identifyReaderProse &&
            BODY_MARGIN_ATTRIBUTES.all { name -> !body.hasAttr(name) || isZeroHtmlMargin(body.attr(name)) }
        val paintStyle = if (identifyReaderProse && !layoutOnly) {
            bodyPaintStyle(stylesheets, sources, dirtyDocument, cleanedDocument)
        } else {
            null
        }
        if (identifyReaderProse) markParagraphFlow(body, dirtyDocument, stylesheets, sources)
        if (layoutOnly) {
            val hasPaper = markSolidBackgrounds(
                body,
                canUseProseGutter && proseLayoutAvailable,
                lookForPaper = identifyReaderProse && dirtyDocument.head().parent()?.hasAttr("style") != true,
            )
            if (canUseProseGutter && proseLayoutAvailable && !hasPaper &&
                !body.hasAttr("data-email-reader-prose") &&
                dirtyDocument.head().parent()?.hasAttr("style") != true
            ) markImageFlowParagraphs(body)
            ReaderWhitePaper.mark(dirtyDocument, body)
            if (hasPaper) ReaderNeutralPaper.mark(
                body, allowBackdrop = emptyHeadStyles || hasBodyResetStylesheet,
            )
        } else if (paintStyle != null) {
            if (paintStyle.hasBackground && paintStyle.onlyNeutralUnconditionalPaint) {
                ReaderNeutralPaper.mark(body, allowBackdrop = true, neutralStylesheetCanvas = true)
            }
            if (canUseProseGutter) markBoundedProse(body, paintStyle.hasPairedCanvas())
        } else if (identifyReaderProse && plainHeadStyles && sources.size == 1) {
            ReaderWhitePaper.mark(dirtyDocument, body, classCss = sources.single(), allowCellGutter = canUseProseGutter)
        }
        // Empty sheets and paragraph block spacing cannot supply a horizontal gutter.
        // Prove only the gutter here. Sender paint still uses the stricter paths above.
        if (canUseProseGutter && !proseLayoutAvailable && paintStyle == null &&
            dirtyDocument.head().parent()?.hasAttr("style") != true &&
            stylesheets.indices.all { index ->
                val sheet = stylesheets[index]
                sheet.parent() === dirtyDocument.head() && when {
                    sheet.attributes().isEmpty() -> containsOnlyCssCommentsAndWhitespace(sources[index]) ||
                        hasOnlyParagraphBlockSpacing(sources[index])
                    sheet.attributes().size() == 1 -> {
                        val media = sheet.attr("media")
                        media.length <= 64 && SCREEN_MEDIA.matches(media) && containsOnlyCssCommentsAndWhitespace(sources[index])
                    }
                    else -> false
                }
            }
        ) markBoundedProse(body, pairedCanvas = false)
        // Empty, unqualified head styles cannot compete with the sole sender class rule.
        val simplePaperCss = if (identifyReaderProse && !layoutOnly && paintStyle == null && plainHeadStyles) {
            sources.singleOrNull { css -> css.any { it !in CSS_WHITESPACE } }
        } else {
            null
        }
        if (identifyReaderProse && !body.hasAttr("data-email-reader-neutral") &&
            ((stylesheets.isEmpty() && body.hasAttr("style")) || simplePaperCss != null) &&
            dirtyDocument.head().parent()?.attributes()?.all { it.key == "lang" || it.key == "dir" } == true &&
            ReaderWhitePaper.optsIntoDarkScheme(dirtyDocument)
        ) {
            ReaderNeutralPaper.markSimpleProse(body, simplePaperCss) { surface, declarations ->
                markSimplePaperProseGutter(surface, declarations, paintComesFromStylesheet = surface !== body)
            }
        }
        if (identifyReaderProse && !layoutOnly && plainHeadStyles && paintStyle == null) {
            ReaderInlineCard.mark(dirtyDocument, body, sources, displayBodyClasses) { label ->
                if (canUseProseGutter) markBoundedProse(label, pairedCanvas = false)
            }
        }
        if ((hasBodyResetStylesheet || paintStyle?.resetsPadding == true) && body.hasAttr("data-email-reader-prose")) {
            // The proven body selector outranks the reader's zero-specificity default.
            val existing = body.attr("style").trimEnd().trimEnd(';')
            body.attr("style", if (existing.isEmpty()) "padding-inline: $READER_GUTTER"
                else "$existing; padding-inline: $READER_GUTTER")
        }
        if (identifyReaderProse && dirtyDocument.head().parent()?.hasAttr("style") != true) {
            ReaderTextEdges.mark(body, sources, displayBodyClasses)
        }
    }

    /** The compact wire cannot distinguish a vertical flex container from block flow. */
    private fun markParagraphFlow(body: Element, original: Document, sheets: List<Element>, sources: List<String>) {
        if (body.childNodeSize() !in 1..MAX_PROSE_NODES || body.childrenSize() == 0 || body.child(0).normalName() != "p" || BODY_MARGIN_ATTRIBUTES.any(body::hasAttr) ||
            original.head().parent()?.hasAttr("style") == true ||
            body.hasAttr("hidden") || !paragraphBoxStyle(body.attr("style"), allowMargin = false)
        ) return
        var explicitFirstTop = false
        for ((index, sheet) in sources.withIndex()) {
            if (containsOnlyCssCommentsAndWhitespace(sheet)) continue
            if (sheets[index].parent() !== original.head() || sheets[index].attributes().size() != 0) return
            // Only an unconditional p rule with simple spacing is understood here.
            val rule = PARAGRAPH_RULE.matchEntire(sheet) ?: return
            if (!sheet.trimStart().startsWith("p", ignoreCase = true) || !hasOnlyParagraphBlockSpacing(sheet)) return
            explicitFirstTop = explicitFirstTop || setsBlockStartMargin(rule.groupValues[1])
        }
        var first = true
        var budget = MAX_PROSE_NODES
        for (child in body.childNodes()) {
            if (child is TextNode && child.isBlank) continue
            if (child !is Element || child.normalName() != "p" || child.hasAttr("hidden") ||
                !paragraphBoxStyle(child.attr("style"), allowMargin = true)
            ) return
            if (first) explicitFirstTop = explicitFirstTop || setsBlockStartMargin(child.attr("style"))
            first = false
            var hasText = false
            val result = NodeTraversor.filter(object : NodeFilter {
                override fun head(node: Node, depth: Int): FilterResult {
                    if (--budget < 0) return FilterResult.STOP
                    if (node is TextNode && !node.isBlank) hasText = true
                    if (depth > 0 && node is Element && (node.normalName() !in FLOW_INLINE_TAGS ||
                            node.hasAttr("style") || node.hasAttr("hidden"))) return FilterResult.STOP
                    return FilterResult.CONTINUE
                }
            }, child)
            if (result == FilterResult.STOP || !hasText) return
        }
        // A quirks-mode body discards only the default first paragraph margin.
        val trimFirst = !explicitFirstTop && body.ownerDocument()?.documentType() == null
        body.attr("data-email-reader-paragraph-flow", if (trimFirst) "quirks" else "collapse")
    }

    private fun paragraphBoxStyle(style: String, allowMargin: Boolean): Boolean =
        style.length <= 256 && style.split(';').all {
            val declaration = it.trim()
            declaration.isEmpty() || TEXT_STYLE.matches(declaration) || FONT_FAMILY.matches(declaration) ||
                LINE_HEIGHT.matches(declaration) || PARAGRAPH_BOX_DECLARATION.matches(declaration) &&
                (allowMargin || !declaration.startsWith("margin", ignoreCase = true))
        }

    private fun setsBlockStartMargin(style: String): Boolean = style.split(';').any {
        it.substringBefore(':').trim().lowercase() in BLOCK_START_MARGINS
    }

    private fun boundedStylesheets(stylesheets: List<Element>): List<String>? {
        if (stylesheets.isEmpty()) return emptyList()
        if (stylesheets.size > MAX_LAYOUT_STYLESHEETS) return null
        // Establish the cumulative budget before splitting any stylesheet into rules.
        val sources = ArrayList<String>(stylesheets.size)
        var remaining = MAX_LAYOUT_CSS_CHARS
        for (stylesheet in stylesheets) {
            if (stylesheet.childNodeSize() == 0) {
                sources.add("")
                continue
            }
            // A parsed style has one raw data node. Read it without copying large CSS strings.
            if (stylesheet.childNodeSize() != 1) return null
            val css = (stylesheet.childNode(0) as? DataNode)?.wholeData ?: return null
            if (css.length > remaining) return null
            remaining -= css.length
            sources.add(css)
        }
        return sources
    }

    private class BodyPaintStyle {
        var paints = false
        var resetsPadding = false
        var hasBackground = false
        var onlyNeutralUnconditionalPaint = true
        val schemes = mutableSetOf("base")
        private val backgrounds = mutableSetOf<String>()
        private val foregrounds = mutableSetOf<String>()
        private var uniquePaint = true

        fun recordPaint(scheme: String, background: Boolean) {
            if (!(if (background) backgrounds else foregrounds).add(scheme)) uniquePaint = false
        }

        fun hasPairedCanvas() = uniquePaint && backgrounds == schemes && foregrounds == schemes
    }

    private fun bodyPaintStyle(
        stylesheets: List<Element>,
        sources: List<String>,
        dirtyDocument: Document,
        cleanedDocument: Document,
    ): BodyPaintStyle? {
        if (sources.size != stylesheets.size) return null
        val head = dirtyDocument.head()
        if (stylesheets.any { it.parent() !== head || it.attributes().size() != 0 }) return null
        if (head.parent()?.hasAttr("style") == true) return null
        val rootClasses = cleanedDocument.head().parent()?.classNames().orEmpty()
        val style = BodyPaintStyle()
        for (css in sources) {
            if (css.all { it in CSS_WHITESPACE }) continue
            if (!parseBodyPaintStyle(css, rootClasses, style)) return null
        }
        return style.takeIf { it.paints }
    }

    /** Recognize solid body paint and zero resets without admitting layout rules. */
    private fun parseBodyPaintStyle(css: String, rootClasses: Set<String>, style: BodyPaintStyle): Boolean {
        var start = 0
        var scheme = ""
        var foundRule = false
        while (start < css.length) {
            if (css[start].isWhitespace()) {
                start++
                continue
            }
            if (css[start] == '}' && scheme.isNotEmpty()) {
                scheme = ""
                start++
                continue
            }

            val open = css.indexOf('{', start)
            if (open < 0) return false
            val selector = css.substring(start, open).trim()
            val media = COLOR_SCHEME_MEDIA.matchEntire(selector)
            if (scheme.isEmpty() && media != null) {
                style.onlyNeutralUnconditionalPaint = false
                scheme = media.groupValues[1].lowercase()
                style.schemes.add(scheme)
                start = open + 1
                continue
            }

            val bodySelector = BODY_PAINT_SELECTOR.matchEntire(selector) ?: return false
            val rootClass = bodySelector.groupValues[1]
            if (rootClass.isNotEmpty() && rootClass !in rootClasses) return false
            val close = css.indexOf('}', open + 1)
            if (close < 0) return false
            val declarations = css.substring(open + 1, close).trim().removeSuffix(";").split(';')
            for (source in declarations) {
                val declaration = source.trim()
                val paint = SOLID_PAINT_DECLARATION.matchEntire(declaration)
                when {
                    paint != null -> {
                        style.paints = true
                        val background = !paint.groupValues[1].equals("color", ignoreCase = true)
                        style.recordPaint(scheme.ifEmpty { "base" }, background)
                        style.hasBackground = style.hasBackground || background
                        val value = paint.groupValues[2]
                        // The bounded solid-paint syntax admits only ASCII text and CSS whitespace.
                        if (source.any { it !in ' '..'~' && it !in "\t\r\n\u000c" }) return false
                        val neutral = ReaderNeutralPaper.isNeutralStylesheetColor(value, background) ?: return false
                        if (!neutral) {
                            style.onlyNeutralUnconditionalPaint = false
                        }
                    }
                    ZERO_RESET_DECLARATION.matches(declaration) -> {
                        style.resetsPadding = style.resetsPadding || declaration.startsWith("padding", ignoreCase = true)
                    }
                    else -> return false
                }
            }
            foundRule = true
            start = close + 1
        }
        return foundRule && scheme.isEmpty()
    }

    private fun isZeroBodyResetStylesheet(stylesheet: Element): Boolean {
        if (stylesheet.attributes().size() != 0 || stylesheet.childNodeSize() != 1) return false
        val css = (stylesheet.childNode(0) as? DataNode)?.wholeData ?: return false
        val reset = ZERO_BODY_RESET.matchEntire(css) ?: return false
        val declarations = reset.groupValues[1].trim().removeSuffix(";").split(';')
        return declarations.all { ZERO_RESET_DECLARATION.matches(it.trim()) }
    }

    private fun hasOnlyParagraphBlockSpacing(css: String): Boolean {
        val rule = PARAGRAPH_RULE.matchEntire(css) ?: return false
        return rule.groupValues[1].split(';').all {
            val declaration = it.trim()
            declaration.isEmpty() || isBlockSpacing(declaration)
        }
    }

    private fun isBlockSpacing(declaration: String): Boolean =
        BLOCK_SPACING.matches(declaration) || VERTICAL_MARGIN.matches(declaration)

    private fun containsOnlyCssCommentsAndWhitespace(css: String): Boolean {
        var offset = 0
        while (offset < css.length) {
            if (css[offset] in CSS_WHITESPACE) {
                offset++
            } else {
                if (!css.startsWith("/*", offset)) return false
                val close = css.indexOf("*/", offset + 2)
                if (close < 0) return false
                offset = close + 2
            }
        }
        return true
    }

    private fun isLayoutOnlyStylesheet(css: String): Boolean {
        val rules = css.split('}')
        if (rules.last().isNotBlank()) return false
        return rules.dropLast(1).all { rule ->
            val opening = rule.indexOf('{')
            if (opening < 0 || !LAYOUT_SELECTOR.matches(rule.substring(0, opening).trim())) return@all false
            rule.substring(opening + 1).split(';').all { declaration ->
                declaration.isBlank() || LAYOUT_DECLARATION.matches(declaration.trim())
            }
        }
    }

    private fun markSolidBackgrounds(body: Element, identifyReaderProse: Boolean, lookForPaper: Boolean): Boolean {
        var hasPaper = false
        var simpleProse = identifyReaderProse
        var protectedDepth = Int.MAX_VALUE
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (node !is Element) return
                // Check layout during the existing sanitizer traversal, including descendants
                // of links. Stop checking as soon as we encounter sender layout.
                if (simpleProse) simpleProse = isProseElement(node)
                if (lookForPaper && !hasPaper && (node.hasAttr("bgcolor") || node.attr("style").let {
                        it.length <= 512 && it.contains("background", ignoreCase = true)
                    })
                ) hasPaper = true
                if (depth >= protectedDepth) return
                val style = node.attr("style")
                // Complex CSS, explicit text color, and native link ink belong to the sender.
                if (node.hasAttr("text") || node.hasAttr("color") || node.tagName() == "a" ||
                    style.any { it in COMPLEX_CSS } || (style.isNotEmpty() && FOREGROUND.containsMatchIn(style))
                ) {
                    protectedDepth = depth
                    return
                }
                var paint = node.attr("bgcolor")
                if (style.contains("background", ignoreCase = true)) {
                    val declarations = BACKGROUND.findAll(style).iterator()
                    if (!declarations.hasNext()) return
                    paint = declarations.next().groupValues[1].trim()
                    if (declarations.hasNext()) return
                }
                if (paint.isEmpty() || node.hasAttr("background")) return
                val ink = contrastInk(paint) ?: return
                node.attr("data-email-reader-ink", ink)
            }

            override fun tail(node: Node, depth: Int) {
                if (depth == protectedDepth) protectedDepth = Int.MAX_VALUE
            }
        }, body)
        if (simpleProse) markReaderProse(body)
        return hasPaper
    }

    private fun markBoundedProse(body: Element, pairedCanvas: Boolean) {
        var exposeCanvas = pairedCanvas
        var foundText = false
        var remaining = MAX_PROSE_NODES
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (--remaining < 0 || node is Element && !isProseElement(node)) return FilterResult.STOP
                if (exposeCanvas && !foundText && node is TextNode) {
                    val text = node.wholeText
                    // A small prefix suffices to distinguish ordinary prose from a blank painted template.
                    foundText = (0 until minOf(64, text.length)).any { !text[it].isWhitespace() }
                }
                if (exposeCanvas && node is Element) {
                    exposeCanvas = node.normalName() in CANVAS_TEXT_TAGS && !node.hasAttr("color") &&
                        !node.hasAttr("text") && (!node.hasAttr("style") || CANVAS_ALIGNMENT.matches(node.attr("style")))
                }
                return FilterResult.CONTINUE
            }
        }, body)
        if (result == FilterResult.CONTINUE) {
            markReaderProse(body)
            if (exposeCanvas && foundText) body.attr("data-email-reader-prose-canvas", "")
        }
    }

    /** Inset text blocks in simple mixed flow without moving or narrowing their image siblings. */
    private fun markImageFlowParagraphs(body: Element) {
        var hasImage = false
        var remaining = MAX_PROSE_NODES
        val result = NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (--remaining < 0) return FilterResult.STOP
                if (node is TextNode) {
                    if (depth == 1 && (node.wholeText.length > 128 || !node.isBlank)) return FilterResult.STOP
                    return FilterResult.CONTINUE
                }
                if (node !is Element) return FilterResult.STOP
                if (depth == 1 && node.normalName() == "img") {
                    if (node.attributes().any { it.key !in FLOW_IMAGE_ATTRIBUTES }) return FilterResult.STOP
                    hasImage = true
                    return FilterResult.CONTINUE
                }
                val allowed = when (depth) {
                    0 -> true
                    1 -> node.normalName() in FLOW_TEXT_BLOCKS
                    else -> node.normalName() in FLOW_INLINE_TAGS
                }
                return if (allowed && isProseElement(node)) FilterResult.CONTINUE else FilterResult.STOP
            }
        }, body)
        if (hasImage && result == FilterResult.CONTINUE) {
            for (child in body.children()) {
                if (child.normalName() in FLOW_TEXT_BLOCKS) markReaderProse(child)
            }
        }
    }

    private fun isProseElement(node: Element): Boolean =
        node.tagName() in PROSE_TAGS && !node.hasAttr("background") &&
            !node.hasAttr("bgcolor") && (!node.hasAttr("style") || isTextStyle(node.attr("style")))

    private fun markSimplePaperProseGutter(surface: Element, declarations: String, paintComesFromStylesheet: Boolean) {
        // The paper proof admits physical padding. Inspect every horizontal value, including
        // shorthand, before adding an inset. Keep the author's vertical shorthand values.
        var hasHorizontalReset = false
        val rewritten = declarations.split(';').map { original ->
            val declaration = original.trim()
            val property = declaration.substringBefore(':').trimEnd().lowercase()
            when (property) {
                "padding" -> {
                    val lengths = declaration.substringAfter(':').trim().split(PADDING_WHITESPACE)
                    val right = lengths.getOrElse(1) { lengths[0] }
                    val left = lengths.getOrElse(3) { right }
                    if (!ZERO_PADDING_LENGTH.matches(right) || !ZERO_PADDING_LENGTH.matches(left)) return
                    hasHorizontalReset = true
                    val top = lengths[0]
                    val bottom = lengths.getOrElse(2) { top }
                    "padding: $top $READER_GUTTER $bottom"
                }
                "padding-left", "padding-right" -> {
                    if (zeroPaddingProperty(declaration) == null) return
                    hasHorizontalReset = true
                    "$property: $READER_GUTTER"
                }
                else -> original
            }
        }.joinToString(";")
        surface.attr("data-email-reader-prose", "")
        if (hasHorizontalReset) {
            // Author padding wins the cascade. Keep the same vertical values and a zero
            // horizontal fallback outside reader projection.
            surface.attr("style", if (paintComesFromStylesheet) "padding-inline: $READER_GUTTER" else rewritten)
        }
    }

    private fun markReaderProse(element: Element) {
        element.attr("data-email-reader-prose", "")
        val style = element.attr("style")
        if (style.contains("padding", ignoreCase = true)) {
            // Inline resets win the cascade. Keep zero as the fallback for non-reader
            // consumers and opt only their horizontal sides into the reader gutter.
            element.attr("style", style.split(';').joinToString(";") { declaration ->
                val trimmed = declaration.trim()
                val property = zeroPaddingProperty(trimmed)
                when (property) {
                    "padding" -> "padding: 0 $READER_GUTTER"
                    "padding-left", "padding-right", "padding-inline", "padding-inline-start", "padding-inline-end" ->
                        "$property: $READER_GUTTER"
                    else -> {
                        val reset = VERTICAL_PADDING_RESET.matchEntire(trimmed) ?: return@joinToString declaration
                        val top = reset.groupValues[1]
                        val bottom = reset.groupValues[2].ifEmpty { top }
                        "padding: $top $READER_GUTTER $bottom"
                    }
                }
            })
        }
    }

    // Legacy HTML margin attributes use non-negative integer pixels.
    private fun isZeroHtmlMargin(value: String): Boolean =
        value.length <= 16 && value.trim().let { it.isNotEmpty() && it.all { digit -> digit == '0' } }

    private fun isTextStyle(style: String): Boolean =
        style.length <= 256 && style.split(';').all {
            val declaration = it.trim()
            declaration.isEmpty() || TEXT_STYLE.matches(declaration) ||
                FONT_FAMILY.matches(declaration) || LINE_HEIGHT.matches(declaration) ||
                ZERO_MARGIN.matches(declaration) || isBlockSpacing(declaration) || zeroPaddingProperty(declaration) != null ||
                VERTICAL_PADDING_RESET.matches(declaration)
        }

    private fun zeroPaddingProperty(declaration: String): String? {
        if (!declaration.startsWith("padding", ignoreCase = true)) return null
        if (!ZERO_PADDING.matches(declaration)) return null
        return declaration.substringBefore(':').trimEnd().lowercase()
    }

    private fun contrastInk(value: String): String? {
        val hex = when (value.lowercase()) {
            "white" -> "ffffff"
            "black" -> "000000"
            else -> if (value.startsWith('#')) value.drop(1) else return null
        }
        val rgb = when (hex.length) {
            3 -> buildString { hex.forEach { append(it).append(it) } }
            6 -> hex
            else -> return null
        }
        if (!rgb.all { it in "0123456789abcdefABCDEF" }) return null
        fun channel(index: Int): Double {
            val srgb = rgb.substring(index, index + 2).toInt(16) / 255.0
            return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        val luminance = 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4)
        return if ((luminance + 0.05) / 0.05 >= 1.05 / (luminance + 0.05)) "black" else "white"
    }

    private companion object {
        val BODY_MARGIN_ATTRIBUTES = setOf("marginwidth", "leftmargin", "rightmargin")
        val CANVAS_TEXT_TAGS = setOf("body", "p", "br", "span", "strong", "b", "em", "i")
        val CANVAS_ALIGNMENT = Regex("""\s*text-align\s*:\s*(?:left|right|start|end|center)\s*;?\s*""", RegexOption.IGNORE_CASE)
        val FLOW_TEXT_BLOCKS = setOf("p", "div", "pre", "h1", "h2", "h3", "h4", "h5", "h6")
        val FLOW_INLINE_TAGS = setOf(
            "span", "br", "b", "strong", "i", "em", "u", "s", "del", "ins", "a", "font", "code", "sup", "sub", "small",
        )
        val FLOW_IMAGE_ATTRIBUTES = setOf("src", "alt", "title", "width", "height")
        val PROSE_TAGS = FLOW_INLINE_TAGS + FLOW_TEXT_BLOCKS + setOf(
            "body", "blockquote", "ul", "ol", "li", "kbd", "samp", "var", "tt", "cite", "q", "strike",
        )
        val TEXT_STYLE = Regex(
            """(?:color|font-size|font-style|font-weight|text-align|text-decoration)\s*:\s*[#a-zA-Z0-9.% -]+""",
            RegexOption.IGNORE_CASE,
        )
        const val FONT_NAME = """(?:[a-z0-9 -]+|'[a-z0-9 -]+'|"[a-z0-9 -]+")"""
        val FONT_FAMILY = Regex("""font-family\s*:\s*$FONT_NAME(?:\s*,\s*$FONT_NAME)*""", RegexOption.IGNORE_CASE)
        val LINE_HEIGHT = Regex(
            """line-height\s*:\s*(?:normal|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%)?)""",
            RegexOption.IGNORE_CASE,
        )
        const val ZERO_LENGTH = """(?:0+(?:\.0+)?|\.0+)(?:px|em|rem|%)?"""
        val ZERO_MARGIN = Regex(
            """margin(?:-left|-right|-top|-bottom|-inline(?:-start|-end)?|-block(?:-start|-end)?)?\s*:\s*$ZERO_LENGTH(?:\s+$ZERO_LENGTH){0,3}""",
            RegexOption.IGNORE_CASE,
        )
        const val READER_GUTTER = "var(--smallthings-email-reader-prose-gutter, 0px)"
        // One-sided or nonzero authored horizontal padding still belongs to the sender.
        const val PADDING_LENGTH_WITH_UNIT = """(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%)"""
        const val VERTICAL_PADDING_LENGTH = """(?:$ZERO_LENGTH|$PADDING_LENGTH_WITH_UNIT)"""
        val BLOCK_START_MARGINS = setOf("margin", "margin-top", "margin-block", "margin-block-start")
        val PARAGRAPH_BOX_DECLARATION = Regex(
            """(?:margin|padding|border)(?:-(?:top|bottom|left|right|block|block-start|block-end))?\s*:\s*[a-z0-9.#% -]+""",
            RegexOption.IGNORE_CASE,
        )
        val PARAGRAPH_RULE = Regex("""\s*(?:p|div)\s*\{([^{}]+)\}\s*""", RegexOption.IGNORE_CASE)
        val BLOCK_SPACING = Regex(
            """(?:margin|padding)-(?:top|bottom|block-start|block-end)\s*:\s*$VERTICAL_PADDING_LENGTH""" +
                """|(?:margin|padding)-block\s*:\s*$VERTICAL_PADDING_LENGTH(?:\s+$VERTICAL_PADDING_LENGTH)?""",
            RegexOption.IGNORE_CASE,
        )
        val VERTICAL_MARGIN = Regex(
            """margin\s*:\s*$VERTICAL_PADDING_LENGTH\s+$ZERO_LENGTH(?:\s+$VERTICAL_PADDING_LENGTH(?:\s+$ZERO_LENGTH)?)?""",
            RegexOption.IGNORE_CASE,
        )
        val VERTICAL_PADDING_RESET = Regex(
            """padding\s*:\s*($VERTICAL_PADDING_LENGTH)\s+$ZERO_LENGTH(?:\s+($VERTICAL_PADDING_LENGTH)(?:\s+$ZERO_LENGTH)?)?""",
            RegexOption.IGNORE_CASE,
        )
        val ZERO_PADDING_LENGTH = Regex(ZERO_LENGTH)
        val PADDING_WHITESPACE = Regex("""\s+""")
        val ZERO_PADDING = Regex(
            """(?:padding\s*:\s*$ZERO_LENGTH(?:\s+$ZERO_LENGTH){0,3}""" +
                """|padding-(?:inline|block)\s*:\s*$ZERO_LENGTH(?:\s+$ZERO_LENGTH)?""" +
                """|padding-(?:left|right|top|bottom|(?:inline|block)-(?:start|end))\s*:\s*$ZERO_LENGTH)""",
            RegexOption.IGNORE_CASE,
        )
        val ZERO_BODY_RESET = Regex("""\s*body\s*\{([^{}]+)\}\s*""", RegexOption.IGNORE_CASE)
        val ZERO_RESET_DECLARATION = Regex(
            """(?:margin|padding)\s*:\s*$ZERO_LENGTH(?:\s+$ZERO_LENGTH){0,3}""",
            RegexOption.IGNORE_CASE,
        )
        val BODY_PAINT_SELECTOR = Regex("""(?:\.([a-z_][a-z0-9_-]*)\s+)?body""", RegexOption.IGNORE_CASE)
        val COLOR_SCHEME_MEDIA = Regex(
            """@media\s*\(\s*prefers-color-scheme\s*:\s*(light|dark)\s*\)""",
            RegexOption.IGNORE_CASE,
        )
        val SOLID_PAINT_DECLARATION = Regex(
            """(color|background(?:-color)?)\s*:\s*([^;{}]{1,64})""",
            RegexOption.IGNORE_CASE,
        )
        const val MAX_PROSE_NODES = 512
        const val CSS_WHITESPACE = " \t\r\n\u000c"
        // Embedded ASCII-only case matching keeps Unicode folds outside the CSS media type.
        val SCREEN_MEDIA = Regex("[$CSS_WHITESPACE]*(?i:screen)[$CSS_WHITESPACE]*")
        const val MAX_LAYOUT_STYLESHEETS = 16
        const val MAX_LAYOUT_CSS_CHARS = 8_192
        const val LAYOUT_LENGTH = """(?:auto|[+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%)?)"""
        val LAYOUT_SELECTOR = Regex("""[a-zA-Z0-9_.*#>,+~ \t\r\n-]+""")
        val LAYOUT_DECLARATION = Regex(
            """(?:margin|padding)(?:-top|-right|-bottom|-left)?\s*:\s*$LAYOUT_LENGTH(?:\s+$LAYOUT_LENGTH){0,3}""",
            RegexOption.IGNORE_CASE,
        )
        const val COMPLEX_CSS = "'\"\\/(){}"
        val FOREGROUND = Regex("""(?:^|;)\s*(?:color|all|-webkit-text-fill-color)\s*:""", RegexOption.IGNORE_CASE)
        val BACKGROUND = Regex("""(?:^|;)\s*background(?:-color)?\s*:\s*([^;]+)""", RegexOption.IGNORE_CASE)
    }

    private fun copyDocumentType(dirtyDocument: Document, cleanedDocument: Document) {
        val type = dirtyDocument.documentType()
        if (type != null) {
            cleanedDocument.insertChildren(0, type.clone())
        }
    }

    private fun copyBodyAttributes(dirtyDocument: Document, cleanedDocument: Document) {
        val cleanedBody = cleanedDocument.body()
        for (attribute in dirtyDocument.body().attributes()) {
            if (attribute.key !in allowedBodyAttributes) continue

            if (attribute.hasDeclaredValue()) {
                cleanedBody.attr(attribute.key, attribute.value)
            } else {
                cleanedBody.attr(attribute.key, true)
            }
        }
    }

    private fun moveStyleTagsOutOfAnchors(document: Document) {
        document.select("a style").forEach { styleEl ->
            val a = styleEl.closest("a") ?: return@forEach
            val html = styleEl.outerHtml()
            styleEl.remove()
            a.before(html)
        }
    }
}
