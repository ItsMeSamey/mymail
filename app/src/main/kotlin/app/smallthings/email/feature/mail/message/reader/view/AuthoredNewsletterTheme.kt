package app.smallthings.email.legacy.view

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Display projection of sanitized author paint. Selectors, media conditions and declaration priority
 * remain with the renderer's CSS engine. Images, links and message bytes stay with their original owners.
 */
internal object AuthoredNewsletterTheme {
    private const val PAPER = "data-email-reader-adaptive-paper"
    private const val GRADIENT = "data-email-reader-local-gradient"
    private const val MAX_SOURCE = 2 * 1024 * 1024
    private const val MAX_ELEMENTS = 12_000
    private const val MAX_STYLE = 128 * 1024
    private const val MAX_ADDED_PAINT = 384 * 1024
    private val localGradient = Regex("""(?:repeating-)?(?:linear|radial|conic)-gradient\([^;{}"'\\]+\)""", RegexOption.IGNORE_CASE)
    private val simpleSelector = Regex("""[a-zA-Z0-9_.*# >,+~:\[\]="/-]{1,140}""")
    private val hidden = Regex("""(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\s*(?:!important\s*)?(?:;|$)""", RegexOption.IGNORE_CASE)
    private val rgb = Regex("""rgb\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*\)""", RegexOption.IGNORE_CASE)
    private val names = mapOf("white" to 0xffffff, "black" to 0, "gray" to 0x808080, "grey" to 0x808080,
        "silver" to 0xc0c0c0, "whitesmoke" to 0xf5f5f5, "ivory" to 0xfffff0, "snow" to 0xfffafa,
        "green" to 0x008000, "teal" to 0x008080, "purple" to 0x800080, "orange" to 0xffa500, "maroon" to 0x800000,
        "navy" to 0x000080, "blue" to 0x0000ff, "red" to 0xff0000)

    fun project(html: String, dark: Boolean, surface: Int, ink: Int, mutedInk: Int, link: Int): String =
        project(html, dark, surface, ink, mutedInk, link, false)

    @JvmOverloads
    fun project(
        html: String,
        dark: Boolean,
        surface: Int,
        ink: Int,
        mutedInk: Int,
        link: Int,
        originalColors: Boolean,
        inspectRows: ((List<Element>) -> Unit)? = null,
    ): String {
        if (html.length > MAX_SOURCE) return html
        val gradientPossible = html.contains("gradient(", true)
        val opacityPossible = html.contains("opacity", true)
        val legacyPossible = html.contains("<font", true) || bodyPaint.containsMatchIn(html)
        if (!gradientPossible && !opacityPossible && !legacyPossible && (originalColors || !html.contains("color", true) && !html.contains("background", true))) return html
        val doc = Jsoup.parse(html)
        doc.outputSettings().prettyPrint(false)
        val elements = doc.getAllElements()
        if (elements.size > MAX_ELEMENTS) return html
        if (!originalColors && inspectRows != null && html.contains("rowspan", ignoreCase = true)) {
            inspectRows(elements)
        }
        val body = doc.body()
        val legacyCss = if (legacyPossible) legacyHints(doc) else ""
        val pagePaper = if (!originalColors && surface ushr 24 == 255) NewsletterPagePaper.find(doc) else emptyList()
        val theme = Paint(surface, ink, mutedInk, link)
        val hints = linkedMapOf<String, String>()
        var addedPaint = 0
        val styles = mutableListOf<PaintRule>()
        val possiblePaper = mutableListOf<Element>()
        val possibleGradient = mutableListOf<Element>()
        var hasUnknownRules = false
        val changes = mutableListOf<() -> Unit>()
        val inspectSenderPaint = gradientPossible || dark && !originalColors
        for (element in if (inspectSenderPaint) elements else emptyList()) {
            if (addedPaint > MAX_ADDED_PAINT && !gradientPossible) return html
            if (element.normalName() == "style") {
                val original = element.data()
                if (original.length > MAX_STYLE) continue
                val media = element.attr("media").trim().lowercase()
                if (media == "print" || element.attr("type").let { it.isNotEmpty() && !it.equals("text/css", true) }) continue
                val rewritten = rules(original) { selector, properties, conditional ->
                    if (properties.contains("background", true)) {
                        val image = effectivePaint(properties, true)
                        val fill = effectivePaint(properties, false)
                        for (part in selector.split(',')) {
                            val target = part.trim()
                            if (styles.size >= 128 || !simpleSelector.matches(target) || target.contains(':')) {
                                hasUnknownRules = true
                            } else if (image != null || fill != null) styles += PaintRule(
                                target, specificity(target), image, fill, conditional || media !in setOf("", "screen", "all"),
                            )
                        }
                    }
                    if (!originalColors && dark && addedPaint <= MAX_ADDED_PAINT) theme.declarations(properties) else properties
                }
                if (rewritten != original) {
                    addedPaint += (rewritten.length - original.length).coerceAtLeast(0)
                    changes += { element.empty().appendChild(DataNode(rewritten)) }
                }
            }
            if (element.hasAttr("style")) {
                val original = element.attr("style")
                if (original.length > MAX_STYLE) continue
                if (gradientPossible && original.contains("gradient(", true) && effectivePaint(original, true)?.gradient == true) {
                    possibleGradient.add(element)
                }
                if (dark && effectivePaint(original, false)?.paper == true) possiblePaper.add(element)
                val rewritten = if (!originalColors && dark && addedPaint <= MAX_ADDED_PAINT) theme.inline(original) else original
                if (rewritten != original) {
                    addedPaint += (rewritten.length - original.length).coerceAtLeast(0)
                    changes += { element.attr("style", rewritten) }
                }
            }
            if (!originalColors && dark && addedPaint <= MAX_ADDED_PAINT && (element.hasAttr("bgcolor") || element.normalName() == "font" && element.hasAttr("color") ||
                    element.normalName() == "body" && element.hasAttr("text") || element.hasAttr("background"))
            ) {
                val declarations = buildString {
                    if (element.hasAttr("bgcolor")) color(element.attr("bgcolor"))?.let { append("background-color:").append(hex(it)).append(';') }
                    val fg = if (element.normalName() == "font") element.attr("color") else element.attr("text")
                    color(fg)?.let { append("color:").append(hex(it)).append(';') }
                }
                if (color(element.attr("bgcolor"))?.let(::paper) == true) possiblePaper.add(element)
                val rewritten = theme.declarations(declarations) +
                    if (element.hasAttr("background")) theme.imageBacking(declarations) else ""
                if (rewritten != declarations) {
                    val id = hints.getOrPut(rewritten) {
                        addedPaint += rewritten.length + 45
                        hints.size.toString()
                    }
                    addedPaint += 30
                    changes += { element.attr("data-email-reader-paint", id) }
                }
            }
        }
        fun selected(image: Boolean, inline: List<Element>): Boolean {
            val eligible = if (image) PaintValue::gradient else PaintValue::paper
            val candidates = LinkedHashSet<Element>()
            for (element in inline) {
                if (candidates.size == 96) break
                candidates.add(element)
            }
            for (rule in styles) {
                if (candidates.size >= 96 || rule.conditional || rule.value(image)?.let(eligible) != true) continue
                try {
                    for (element in doc.select(rule.selector)) {
                        candidates.add(element)
                        if (candidates.size >= 96) break
                    }
                } catch (_: org.jsoup.select.Selector.SelectorParseException) {
                    continue
                }
            }
            return candidates.any { element ->
                val direct = effectivePaint(element.attr("style"), image)
                var winner = direct ?: if (!image && element.hasAttr("bgcolor")) PaintValue(element.attr("bgcolor"), false) else null
                var rank = if (direct == null) -1 else 100_000
                var ambiguous = image && hasUnknownRules && direct?.important != true
                for (rule in styles) {
                    val value = rule.value(image) ?: continue
                    if (winner?.important == true && !value.important || winner?.important == value.important && rank > rule.rank) continue
                    val matches = try { element.`is`(rule.selector) } catch (_: org.jsoup.select.Selector.SelectorParseException) { false }
                    if (!matches) continue
                    if (rule.conditional) {
                        if (!eligible(value)) ambiguous = true
                    } else {
                        winner = value
                        rank = rule.rank
                    }
                }
                !ambiguous && winner?.let(eligible) == true && hasContent(element)
            }
        }
        val hasGradient = gradientPossible && selected(true, possibleGradient)
        val adapt = !originalColors && dark && addedPaint <= MAX_ADDED_PAINT && surface ushr 24 == 255 && ink ushr 24 == 255 &&
            selected(false, possiblePaper)
        val buttonPapers = if (adapt) ArrayList<Element>() else null
        val guard = if (originalColors && !opacityPossible) emptyList() else
            AuthoredTextContrast.plan(doc, elements, dark, surface, ink, mutedInk, link,
                visibilityOnly = originalColors, buttonPapers = buttonPapers)
        if (!adapt && !hasGradient && guard.isEmpty() && legacyCss.isEmpty() && pagePaper.isEmpty()) return html
        if (guard.any { it.needsDefaultLink }) {
            doc.head().prependElement("style").appendChild(DataNode(AuthoredTextContrast.defaultLinkRule(link)))
        }
        if (adapt) {
            changes.forEach { it() }
            buttonPapers?.forEach { it.attr("data-email-reader-button-paper", "") }
            body.attr(PAPER, "")
            val css = buildString {
                append(theme.defaults())
                if (!buttonPapers.isNullOrEmpty()) {
                    append(":where([data-email-reader-button-paper]){--mail-paper:initial;--mail-offwhite:initial;" +
                        "--mail-allow-dark: ;--mail-allow-source:initial}")
                }
                for ((declarations, id) in hints) append(":where([data-email-reader-paint=\"").append(id).append("\"]){").append(declarations).append('}')
            }
            doc.head().prependElement("style").appendChild(DataNode(css))
        }
        if (legacyCss.isNotEmpty()) doc.head().prependElement("style").appendChild(DataNode(legacyCss))
        guard.forEach { it.apply() }
        for (wrapper in pagePaper) {
            wrapper.attr("style", wrapper.attr("style") + ";background-color:transparent!important")
        }
        if (hasGradient) body.attr(GRADIENT, "")
        if (guard.any { it.needsInvisibleLayout }) body.attr("data-email-reader-invisible-layout", "")
        return doc.outerHtml()
    }

    private val bodyPaint = Regex("""<body\b[^>]{0,2048}\s(?:text|link|vlink|alink)\s*=""", RegexOption.IGNORE_CASE)

    // The compact renderer does not apply every HTML presentational hint. Zero specificity and
    // insertion before sender styles preserve the CSS precedence of these HTML attributes.
    private fun legacyHints(doc: org.jsoup.nodes.Document): String = buildString {
        val colors = linkedMapOf<Int, Int>()
        for (font in doc.select("font[color]")) {
            val value = color(font.attr("color")) ?: continue
            val id = colors[value] ?: colors.size.takeIf { it < 256 }?.also { colors[value] = it } ?: continue
            font.attr("data-email-reader-font", id.toString())
        }
        for ((value, id) in colors) append(":where(font[data-email-reader-font='").append(id).append("']){color:").append(hex(value)).append('}')
        val body = doc.body()
        for ((attr, subject) in mapOf("text" to "body", "link" to "body a:link", "vlink" to "body a:visited", "alink" to "body a:active")) {
            val value = color(body.attr(attr)) ?: continue
            append(":where(").append(subject).append("){color:").append(hex(value)).append('}')
        }
    }

    private fun hasContent(element: Element): Boolean {
        var parent: Element? = element
        while (parent != null) {
            if (parent.hasAttr("hidden") || hidden.containsMatchIn(parent.attr("style")) || parent.normalName() == "head") return false
            parent = parent.parent()
        }
        val pending = java.util.ArrayDeque<org.jsoup.nodes.Node>()
        pending.add(element)
        var inspected = 0
        while (!pending.isEmpty() && inspected++ < MAX_ELEMENTS) {
            val node = pending.removeLast()
            if (node is TextNode && !node.isBlank) return true
            if (node is Element && !node.hasAttr("hidden") && !hidden.containsMatchIn(node.attr("style"))) {
                for (index in node.childNodeSize() - 1 downTo 0) pending.add(node.childNode(index))
            }
        }
        return false
    }

    private data class PaintValue(val source: String, val important: Boolean, val shorthand: ReaderBackgroundShorthand? = null) {
        val paper: Boolean get() {
            val rgb = if (shorthand == null) color(source) else (shorthand as? ReaderBackgroundShorthand.Solid)?.argb?.takeIf { it ushr 24 == 255 }
            return rgb?.let(AuthoredNewsletterTheme::paper) == true
        }
        val gradient: Boolean get() = localGradient.matches(source) && !source.contains("url(", true) &&
            split(source.substringAfter('(').dropLast(1), ',').count { stop ->
                val text = stop.trim()
                color(if (text.startsWith("rgb(", true)) text.substringBefore(')') + ")" else text.substringBefore(' ')) != null
            } >= 2
    }

    private data class PaintRule(val selector: String, val rank: Int, val image: PaintValue?, val fill: PaintValue?, val conditional: Boolean) {
        fun value(forImage: Boolean) = if (forImage) image else fill
    }

    private val selectorType = Regex("""(?:^|[ >+~])\s*[a-zA-Z]""")
    private fun specificity(selector: String) = selector.count { it == '#' } * 1024 +
        selector.count { it == '.' || it == '[' } * 32 + selectorType.findAll(selector).count()

    private fun effectivePaint(css: String, image: Boolean): PaintValue? {
        if (!css.contains("background", true) && !css.contains("all", true)) return null
        var result: PaintValue? = null
        val property = if (image) "background-image" else "background-color"
        for (entry in split(css, ';')) {
            val name = entry.substringBefore(':').trim()
            if (!name.equals(property, true) && !name.equals("background", true) && !name.equals("all", true)) continue
            val raw = entry.substringAfter(':', "").trim { it in ReaderBackgroundShorthand.CSS_SPACE }
            val important = raw.substringAfterLast('!', "").trim().equals("important", true)
            if (result?.important == true && !important) continue
            val value = if (important) raw.substringBeforeLast('!').trim { it in ReaderBackgroundShorthand.CSS_SPACE } else raw
            val shorthand = if (name.equals("background", true) && !image) ReaderBackgroundShorthand.parse(value) else null
            result = PaintValue(value, important, shorthand)
        }
        return result
    }

    private class Paint(val surface: Int, val ink: Int, val muted: Int, val link: Int) {
        private val fg = "var(--mail-use-dark,var(--mail-ink-dark," + hex(ink) + ")) var(--mail-use-source,var(--mail-ink-source,var(--mail-contrast,black)))"
        private val cache = mutableMapOf<Int, String>()
        // Sender inline styles often repeat on each table row. Element context stays in AuthoredTextContrast.
        private val inlineDeclarations = HashMap<String, String>()
        private var inlineCharacters = 0

        fun inline(css: String): String {
            inlineDeclarations[css]?.let { return it }
            val result = declarations(css)
            val cost = css.length + if (result === css) 0 else result.length
            if (inlineDeclarations.size < 64 && inlineCharacters + cost <= 16 * 1024) {
                inlineDeclarations[css] = result
                inlineCharacters += cost
            }
            return result
        }

        fun defaults() = """
            :where(body[$PAPER]){--mail-use-dark:initial;--mail-use-source: ;--mail-allow-dark:initial;--mail-allow-source: ;--mail-paper:${hex(surface)};--mail-offwhite:${hex(mix(surface, ink, 0.07))};}
            :where(body[$PAPER] a:any-link){color:var(--mail-use-dark,${hex(link)}) var(--mail-use-source,LinkText)}
        """.trimIndent()

        private fun island(contrast: String) = "--mail-use-dark: ;--mail-use-source:initial;--mail-allow-dark: ;--mail-allow-source:initial;" +
            "--mail-paper:initial;--mail-offwhite:initial;--mail-contrast:$contrast"

        fun imageBacking(declarations: String): String {
            val foreground = declarations.split(';').firstOrNull { it.startsWith("color:") }?.substringAfter(':')?.let(::color)
            val backing = if (foreground != null && luminance(foreground) > .45) "#222" else "#fff"
            return ";background-color:var(--mail-ink-backing,$backing);" + island(if (backing == "#222") "white" else "black") + ";color:$fg;"
        }

        fun declarations(css: String): String {
            if (css.isEmpty() || css.contains("/*") || css.contains('\\') ||
                !(css.contains("color", true) || css.contains("background", true))
            ) return css
            val parts = split(css, ';')
            var changed = false
            var image = false
            var hasSolid = false
            var hasInk = false
            var solid: Int? = null
            var chosenInk: Int? = null
            var imageImportant = ""
            val output = parts.map { entry ->
                val sep = entry.indexOf(':')
                if (sep < 0) return@map entry
                val name = entry.substring(0, sep).trim().lowercase()
                val raw = entry.substring(sep + 1).trim { it in ReaderBackgroundShorthand.CSS_SPACE }
                val value = raw.substringBeforeLast('!', raw).trim { it in ReaderBackgroundShorthand.CSS_SPACE }
                val priority = if (raw == value) "" else if (raw.substringAfterLast('!').trim().equals("important", true)) " !important" else return@map entry
                val shorthand = if (name == "background") ReaderBackgroundShorthand.parse(value) else null
                val flat = shorthand as? ReaderBackgroundShorthand.Solid
                val literal = if (shorthand == null) color(value) else flat?.argb?.takeIf { it ushr 24 == 255 }
                when (name) {
                    "color" -> {
                        hasInk = true
                        if (literal == null) {
                            if (value.equals("transparent", true) || value.startsWith("rgba(", true) || value.startsWith("hsla(", true)) {
                                changed = true
                                return@map "--mail-ink-source:$value$priority;--mail-ink-dark:$value$priority;$entry"
                            }
                            return@map entry
                        }
                        chosenInk = literal
                        changed = true
                        val backing = if (luminance(literal) > .179) "#171717" else "#fff"
                        "--mail-ink-source:$value$priority;--mail-ink-dark:${cache.getOrPut(literal) { darkInk(literal) }}$priority;" +
                            "--mail-ink-backing:$backing$priority;color:$fg$priority"
                    }
                    "background", "background-color", "background-image" -> {
                        if (shorthand is ReaderBackgroundShorthand.Image) {
                            image = true
                            imageImportant = priority
                            return@map entry
                        }
                        if (shorthand != null && (flat == null || literal == null)) return@map entry
                        if (name != "background-color" && localGradient.matches(value) && value.contains(',') && !value.contains("url(", true)) {
                            image = true
                            imageImportant = priority
                            return@map entry
                        }
                        if (name != "background-color" && value.contains("url(", true)) {
                            image = true
                            imageImportant = priority
                            return@map entry
                        }
                        if (name == "background-image" || literal == null) return@map entry
                        changed = true
                        hasSolid = true
                        solid = literal
                        if (paper(literal)) {
                            val variable = if (luminance(literal) > .86) "--mail-paper" else "--mail-offwhite"
                            val fill = if (flat == null) "$name:var($variable,$value)$priority"
                                else "$entry;background-color:var($variable,${flat.token})$priority"
                            "$fill;--mail-use-dark:var(--mail-allow-dark)$priority;" +
                                "--mail-use-source:var(--mail-allow-source)$priority;--mail-contrast:black$priority"
                        } else {
                            val contrast = if (luminance(literal) > .179) "black" else "white"
                            "$entry;" + island(contrast).split(';').joinToString(";") { it + priority }
                        }
                    }
                    else -> entry
                }
            }
            if (!changed && !image) return css
            return buildString {
                append(output.joinToString(";"))
                if (image) {
                    val bright = chosenInk?.let(::luminance)?.let { it > .45 } == true
                    append(';').append(island(if (bright) "white" else "black").split(';').joinToString(";") { it + imageImportant })
                    // CSS images are subject to normal Mail image policy. Keep authored ink legible when one is blocked.
                    if (!hasSolid || solid?.let(::paper) == true) append(";background-color:var(--mail-ink-backing,").append(if (bright) "#222" else "#fff").append(')').append(imageImportant)
                }
                if ((hasSolid || image) && !hasInk) append(";color:").append(fg)
            }
        }

        private fun darkInk(value: Int): String {
            val mutedNeutral = chroma(value) < 24
            val preferred = if (mutedNeutral && luminance(value) < .72) {
                if (luminance(value) < .055) ink else muted
            } else value
            if (contrast(preferred, surface) >= 4.7) return hex(preferred)
            for (step in 1..10) {
                val lifted = mix(preferred, ink, step / 10.0)
                if (contrast(lifted, surface) >= 4.7) return hex(lifted)
            }
            return hex(ink)
        }
    }

    internal fun rules(css: String, conditional: Boolean = false, depth: Int = 0, edit: (String, String, Boolean) -> String): String {
        if (depth > 6 || css.contains("/*") || css.contains('\\')) return css
        var start = 0
        var opening = -1
        var braces = 0
        var quote = ' '
        val result = StringBuilder(css.length)
        for (index in css.indices) {
            val ch = css[index]
            if (quote != ' ') {
                if (ch == quote) quote = ' '
            } else when (ch) {
                '\'', '"' -> quote = ch
                '{' -> if (braces++ == 0) opening = index
                '}' -> if (--braces == 0 && opening >= 0) {
                    val selector = css.substring(start, opening).trim()
                    val properties = css.substring(opening + 1, index)
                    result.append(css, start, opening + 1)
                    result.append(when {
                        selector.startsWith("@media", true) || selector.startsWith("@supports", true) ->
                            rules(properties, true, depth + 1, edit)
                        selector.startsWith('@') || selector.contains("html:not([data-email-reader])") || properties.contains('{') -> properties
                        else -> edit(selector, properties, conditional)
                    }).append('}')
                    start = index + 1
                }
            }
            if (braces < 0) return css
        }
        if (braces != 0 || quote != ' ') return css
        return result.append(css, start, css.length).toString()
    }

    internal fun split(css: String, separator: Char): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        var quote = ' '
        var nesting = 0
        for (i in css.indices) {
            val c = css[i]
            if (quote != ' ') {
                if (c == quote) quote = ' '
            } else when (c) {
                '\'', '"' -> quote = c
                '(' -> nesting++
                ')' -> nesting--
                separator -> if (nesting == 0) { parts.add(css.substring(start, i)); start = i + 1 }
            }
        }
        parts.add(css.substring(start))
        return parts
    }

    internal fun color(input: String): Int? {
        val value = input.trim()
        if (value.length > 30) return null
        val named = names[value.lowercase()]
        if (named != null) return named
        if (value.startsWith('#')) {
            val v = value.drop(1)
            if (v.any { it !in "0123456789abcdefABCDEF" }) return null
            return when (v.length) {
                3 -> (v[0].digitToInt(16) * 0x110000) or (v[1].digitToInt(16) * 0x1100) or (v[2].digitToInt(16) * 0x11)
                4 -> if (v.last().equals('f', true)) color("#" + v.take(3)) else null
                6 -> v.toIntOrNull(16)
                8 -> if (v.endsWith("ff", true)) v.take(6).toIntOrNull(16) else null
                else -> null
            }
        }
        val match = rgb.matchEntire(value) ?: return null
        val (r, g, b) = match.destructured
        val channels = listOf(r.toInt(), g.toInt(), b.toInt())
        if (channels.any { it > 255 }) return null
        return (channels[0] shl 16) or (channels[1] shl 8) or channels[2]
    }

    private fun red(c: Int) = c ushr 16 and 255
    private fun green(c: Int) = c ushr 8 and 255
    private fun blue(c: Int) = c and 255
    private fun chroma(c: Int) = maxOf(red(c), green(c), blue(c)) - minOf(red(c), green(c), blue(c))
    internal fun paper(c: Int) = chroma(c) <= 20 && minOf(red(c), green(c), blue(c)) >= 205
    private fun hex(c: Int) = "#" + (c and 0xffffff).toString(16).padStart(6, '0')
    private fun mix(a: Int, b: Int, weight: Double): Int {
        fun channel(x: Int, y: Int) = (x + (y - x) * weight).roundToInt()
        return (channel(red(a), red(b)) shl 16) or (channel(green(a), green(b)) shl 8) or channel(blue(a), blue(b))
    }
    private val linear = DoubleArray(256) {
        val v = it / 255.0
        if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
    private fun luminance(c: Int) = .2126 * linear[red(c)] + .7152 * linear[green(c)] + .0722 * linear[blue(c)]
    private fun contrast(a: Int, b: Int): Double {
        val l = luminance(a)
        val r = luminance(b)
        return (max(l, r) + .05) / (min(l, r) + .05)
    }
}
