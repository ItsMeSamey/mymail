package app.smallthings.email.legacy.view

import java.util.IdentityHashMap
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.select.Selector
import org.smallthingz.blitz.ReaderTextContrast
import kotlin.math.roundToInt

internal object AuthoredTextContrast {
    internal class Edit(
        private val el: Element,
        private val bg: Int? = null,
        private val fg: Int? = null,
        private val textBacking: Int? = null,
        private val extendedInk: Int? = null,
        val needsInvisibleLayout: Boolean = false,
        private val hideFromAccessibility: Boolean = false,
        private val removeDirectContentOnly: Boolean = false,
        private val fillImportant: Boolean = true,
        private val inkImportant: Boolean = true,
        private val localInk: Int? = null,
    ) {
        fun removeFromReadableCopy() {
            if (!removeDirectContentOnly || el.childrenSize() == 0) el.remove()
            else el.textNodes().forEach { it.remove() }
        }
        fun apply() {
            if (hideFromAccessibility) el.attr("aria-hidden", "true").attr("inert", "")
            val paint = buildString {
                if (bg != null) append(";background-color:").append(css(bg)).append(if (fillImportant) " !important" else "")
                if (fg != null) append(";color:").append(css(fg)).append(if (inkImportant) " !important" else "")
            }
            if (extendedInk != null) el.attr("data-email-reader-canvas-ink", css(extendedInk))
            if (paint.isNotEmpty()) el.attr("style", el.attr("style") + paint)
            if (textBacking != null) for (text in el.textNodes().filterNot { it.isBlank }) {
                val span = Element("span").attr("style", "background-color:" + css(textBacking) +
                    " !important;color:" + (localInk?.let { css(it) + " !important" } ?: "inherit"))
                text.before(span)
                span.appendChild(text)
            }
        }
    }
    private data class Decl(val value: String, val rank: Int, val important: Boolean = false, val shorthand: ReaderBackgroundShorthand? = null)
    private data class Context(val bg: Int, val sourceInk: Int, val ink: Int, val vars: Map<String, String>,
        val hidden: Boolean = false, val adapted: Boolean = false, val button: Boolean = false, val image: String? = null, val invisibleOwner: Element? = null, val readableVisibilityHidden: Boolean = false, val browserBg: Int = bg, val unprovenPaint: Boolean = false)
    private val props = setOf("all", "background", "background-image", "background-color", "color", "display", "visibility", "opacity", "font-size")
    private val selector = Regex("""[a-zA-Z0-9_.*# >+~:\[\]="/-]{1,160}""")
    private val rgb = Regex("""rgba?\(([^)]{1,80})\)""", RegexOption.IGNORE_CASE)
    private val colorStop = Regex("""#[0-9a-f]{3,8}\b|rgba?\([^)]{1,80}\)|\b(?:white|black|navy|blue|red|yellow|green)\b""", RegexOption.IGNORE_CASE)
    private val visibilityProps = setOf("opacity", "display", "visibility", "font-size")
    private val nonContentTags = setOf("#root", "head", "style", "meta", "title", "link")
    private val buttonTags = setOf("a", "button", "input")
    private val zeroTextSizes = setOf("0", "0px", "0em")
    private const val LIMIT = 48000

    /** Only for a locally owned document about to be simplified into text. */
    fun removeInvisibleContent(doc: Document) {
        plan(doc, doc.getAllElements(), true, -0x1000000, -1, -1, -1, visibilityOnly = true, readable = true)
            .forEach { it.removeFromReadableCopy() }
    }

    fun plan(doc: Document, elements: List<Element>, dark: Boolean, surface: Int, ink: Int, muted: Int, link: Int,
        visibilityOnly: Boolean = false, readable: Boolean = false): List<Edit> {
        if (surface ushr 24 != 255 || ink ushr 24 != 255) return emptyList()
        val cssRules = IdentityHashMap<Element, MutableMap<String, Decl>>()
        var matches = 0
        var count = 0
        var incompletePaintRules = false
        for (sheet in doc.select("style")) {
            val media = sheet.attr("media").lowercase().trim()
            if (media == "print" || sheet.attr("type").let { it.isNotEmpty() && !it.equals("text/css", true) }) continue
            val css = sheet.data()
            if (media !in setOf("", "all", "screen") || css.length > 128 * 1024 || "/*" in css || '\\' in css) {
                incompletePaintRules = true
                continue
            }
            if ('@' in css && maySetPaint(css)) incompletePaintRules = true
            AuthoredNewsletterTheme.rules(css) { selectors, properties, conditional ->
                if (count >= 256 && maySetPaint(properties)) incompletePaintRules = true
                if (!conditional && matches < LIMIT && count < 256) {
                    val parsed = parse(properties, 0).let { all ->
                        if (readable) all.filterKeys { it.startsWith("--") || it in visibilityProps } else all
                    }
                    if (parsed.isNotEmpty()) for (raw in selectors.split(',')) {
                        val sel = raw.trim()
                        if (count++ >= 256 || !selector.matches(sel) || sel.contains(':') && sel != ":root") {
                            if (maySetPaint(properties)) incompletePaintRules = true
                            continue
                        }
                        val targets = try { doc.select(if (sel == ":root") "html" else sel) } catch (_: Selector.SelectorParseException) {
                            if (maySetPaint(properties)) incompletePaintRules = true
                            continue
                        }
                        val rank = (sel.count { it == '#' } * 1024 + sel.count { it == '.' || it == '[' || it == ':' } * 32 +
                            sel.split(' ', '>', '+', '~').count { it.firstOrNull()?.isLetter() == true }) * 512 + count
                        for (el in targets) {
                            if (++matches > LIMIT) break
                            val map = cssRules.getOrPut(el) { mutableMapOf() }
                            for ((name, value) in parsed) put(map, name, value.copy(rank = value.rank + rank))
                        }
                    }
                }
                properties
            }
        }
        if (matches > LIMIT) {
            if (!readable) return emptyList()
            // Preserve direct facts if the stylesheet cascade exceeds the readable-copy budget.
            cssRules.clear()
        }
        // Reuse declarations within this document. Apply stylesheet priority separately per element.
        val inlineStyles = HashMap<String, Map<String, Decl>>()
        val parsedColors = HashMap<String, Int>()
        fun parsedColor(value: String?): Int? {
            if (value.isNullOrEmpty()) return null
            return parsedColors[value] ?: argb(value)?.also { color ->
                if (parsedColors.size < 128 && value.length <= 128) parsedColors[value] = color
            }
        }
        val contexts = IdentityHashMap<Element, Context>()
        // A transparent page can show the native backdrop or Chromium's ordinary system canvas.
        // The latter was sampled on a fully transparent selected document in both color schemes.
        val defaults = Context(surface, ink, ink, emptyMap(), browserBg = if (dark) 0xff121212.toInt() else -1)
        val edits = mutableListOf<Edit>()
        val invisible = linkedSetOf<Element>()
        val animatedOpacity = doc.select("style").any { sheet ->
            val css = sheet.data()
            css.contains("opacity", true) && (css.contains("animation", true) || css.contains("transition", true) ||
                css.contains(":hover", true) || css.contains(":focus", true))
        }
        for (el in elements) {
            val name = el.normalName()
            if (name in nonContentTags) continue
            val parent = contexts[el.parent()] ?: defaults
            if (parent.hidden) { contexts[el] = parent; continue }
            val stylesheet = cssRules[el]
            val inline = el.attr("style")
            val rules = if (inline.isBlank() || inline.length > 128 * 1024) {
                stylesheet.orEmpty()
            } else {
                val direct = inlineStyles[inline] ?: parse(inline, 100000000).also {
                    if (inlineStyles.size < 128 && inline.length <= 2048) inlineStyles[inline] = it
                }
                if (stylesheet == null) direct else stylesheet.apply {
                    for ((property, value) in direct) put(this, property, value)
                }
            }
            val vars = if (rules.keys.none { it.startsWith("--") }) parent.vars else {
                parent.vars + rules.filterKeys { it.startsWith("--") }.mapValues { it.value.value }
            }
            fun prop(k: String) = rules[k]?.value?.let { resolve(it, vars) }
            val visibilityHidden = when (prop("visibility")) {
                "visible", "initial" -> false
                "hidden", "collapse" -> true
                else -> parent.readableVisibilityHidden
            }
            val hidden = el.hasAttr("hidden") || prop("display") == "none" || (!readable && visibilityHidden)
            if (hidden) {
                if (readable) edits += Edit(el)
                contexts[el] = parent.copy(hidden = true)
                continue
            }
            val zeroOpacity = prop("opacity")?.removeSuffix("%")?.trim()?.toDoubleOrNull()?.let { it <= 0.0 } == true
            val owner = parent.invisibleOwner ?: el.takeIf { zeroOpacity && prop("display") != "contents" }
            if (owner != null) {
                val drawsText = prop("font-size") !in zeroTextSizes && el.hasDirectText()
                val drawsImage = name == "img" && el.hasAttr("src") && el.attr("width") != "0" && el.attr("height") != "0"
                if (readable || drawsText || drawsImage) invisible.add(owner)
                contexts[el] = parent.copy(vars = vars, invisibleOwner = owner)
                continue
            }
            if (readable && visibilityHidden) edits += Edit(el, removeDirectContentOnly = true)
            if (visibilityOnly) {
                contexts[el] = parent.copy(vars = vars, readableVisibilityHidden = readable && visibilityHidden)
                continue
            }
            val explicit = prop("color") ?: when (name) {
                "font" -> el.attr("color")
                "body" -> el.attr("text")
                else -> null
            }
            val raw = parsedColor(explicit) ?: if (name == "a" && el.hasAttr("href")) link else parent.sourceInk
            val visible = el.hasDirectText()
            val button = parent.button || name in buttonTags ||
                name == "td" && el.childrenSize() == 1 && el.child(0).normalName() == "a" && !visible
            val fillDecl = rules["background-color"]
            val imageDecl = rules["background-image"]
            val fillPaint = fillDecl?.shorthand?.resolved(vars)
            val imagePaint = if (imageDecl?.shorthand === fillDecl?.shorthand) fillPaint else imageDecl?.shorthand?.resolved(vars)
            val fill = when (fillPaint) {
                null -> parsedColor(prop("background-color") ?: el.attr("bgcolor"))
                is ReaderBackgroundShorthand.Solid -> fillPaint.argb
                is ReaderBackgroundShorthand.Image -> 0 // A lone image resets background-color.
                else -> null
            }
            val image = when {
                imagePaint is ReaderBackgroundShorthand.Image -> imagePaint.source
                imagePaint != null -> null
                imageDecl != null -> prop("background-image")?.takeUnless { it.equals("none", true) }
                else -> el.attr("background").takeIf { it.isNotBlank() }
            }
            // A shorthand sets both longhands. A later declaration can replace either independently.
            val qualifiedShorthand = (fillPaint as? ReaderBackgroundShorthand.Solid)?.hasRepeat == true ||
                fillDecl?.shorthand is ReaderBackgroundShorthand.Variable
            val unproven = fillPaint === ReaderBackgroundShorthand.Unproven || imagePaint === ReaderBackgroundShorthand.Unproven ||
                (qualifiedShorthand && incompletePaintRules) || (parent.unprovenPaint && fill?.ushr(24) != 255)
            val activeImage = image ?: if (fill?.ushr(24) == 255) null else parent.image
            val paper = !unproven && !button && image == null && fill != null && fill ushr 24 == 255 && neutral(fill) &&
                (if (dark) level(fill) >= 204 else level(fill) <= 72)
            val bg = if (paper) surface else if (fill == null) parent.bg else ReaderTextContrast.over(fill, parent.bg)
            val browserBg = when {
                paper || parent.browserBg == parent.bg -> bg
                fill == null -> parent.browserBg
                else -> ReaderTextContrast.over(fill, parent.browserBg)
            }
            val adapted = paper || (image == null && fill?.ushr(24) != 255 && parent.adapted)
            val target = if (adapted && neutral(raw) && raw ushr 24 > 0 && (if (dark) level(raw) < 195 else level(raw) > 65)) {
                val tone = if (if (dark) level(raw) < 64 else level(raw) > 195) ink else muted
                (raw and -0x1000000) or (tone and 0xffffff)
            } else raw
            val gradientReadable = visible && !unproven && activeImage != null && safeGradient(activeImage, target)
            val guarded = if (!visible || gradientReadable) target else ReaderTextContrast.foreground(target, bg)
            val matte = name == "img" && adapted && fill == null && (el.attr("src").startsWith("cid:", true) ||
                el.attr("alt").contains("logo", true) || el.attr("height").toIntOrNull()?.let { it in 1..96 } == true)
            val old = if (explicit.isNullOrBlank() && name != "a") parent.ink else raw
            val needsInk = visible && raw ushr 24 > 0 && (guarded != old || guarded != raw)
            val backing = if (visible && raw ushr 24 > 0 && (unproven || activeImage != null) && !gradientReadable) {
                if (ReaderTextContrast.foreground(target, 0xff000000.toInt()) == target) 0xff000000.toInt() else 0xffffffff.toInt()
            } else null
            val effective = if (backing != null) ReaderTextContrast.foreground(target, backing) else guarded
            val extendedInk = if (visible && !unproven && activeImage == null && bg != browserBg && raw ushr 24 > 0 &&
                ReaderTextContrast.foreground(guarded, browserBg) != guarded
            ) {
                // Prefer the current normal/muted role for neutral copy. For brand ink first
                // try the minimum correction on the browser surface. Keep the native fallback.
                val adjusted = ReaderTextContrast.foreground(target, browserBg)
                val tone = if (if (dark) level(raw) < 64 else level(raw) > 195) ink else muted
                val preferred = if (neutral(raw)) tone else adjusted
                listOf(preferred, adjusted, ink, muted).firstOrNull {
                    ReaderTextContrast.foreground(it, browserBg) == it && ReaderTextContrast.foreground(it, bg) == it
                } ?: adjusted
            } else null
            val fillEdit = when { paper -> surface; matte -> if (dark) 0xffffffff.toInt() else 0xff171717.toInt(); else -> null }
            if (fillEdit != null || needsInk || backing != null || extendedInk != null) {
                val localInk = if (unproven && backing != null) effective else null
                val applied = if (localInk == null && (needsInk || backing != null)) effective else null
                edits += Edit(el, fillEdit, applied, backing, extendedInk,
                    fillImportant = !qualifiedShorthand || fillDecl?.important == true,
                    inkImportant = !qualifiedShorthand || rules["color"]?.important == true,
                    localInk = localInk)
            }
            contexts[el] = Context(bg, raw, if (!unproven && (needsInk || backing != null)) effective else old, vars,
                adapted = adapted, button = button, image = activeImage, browserBg = browserBg, unprovenPaint = unproven)
        }
        for (owner in invisible) {
            val inlineAnimated = owner.attr("style").let { it.contains("animation", true) || it.contains("transition", true) }
            edits += Edit(owner, needsInvisibleLayout = true, hideFromAccessibility = !animatedOpacity && !inlineAnimated)
        }
        return edits
    }

    private fun Element.hasDirectText(): Boolean {
        for (index in 0 until childNodeSize()) {
            val node = childNode(index)
            if (node is TextNode && !node.isBlank) return true
        }
        return false
    }

    private fun safeGradient(image: String, ink: Int): Boolean {
        if (!image.contains("gradient(", true) || image.contains("url(", true)) return false
        val stops = colorStop.findAll(image).mapNotNull { argb(it.value) }.take(16).toList()
        if (stops.size < 2 || stops.any { it ushr 24 != 255 }) return false
        // Bound the entire channel envelope, including gradients with crossing RGB channels.
        // This also covers transitions whose lightest individual channels occur at different stops.
        var darkest = -0x1000000
        var brightest = -0x1000000
        var above = true
        var below = true
        for (shift in listOf(16, 8, 0)) {
            val low = stops.minOf { it ushr shift and 255 }
            val high = stops.maxOf { it ushr shift and 255 }
            darkest = darkest or (low shl shift)
            brightest = brightest or (high shl shift)
            val channel = ink ushr shift and 255
            above = above && channel >= high
            below = below && channel <= low
        }
        return above && ReaderTextContrast.foreground(ink, brightest) == ink ||
            below && ReaderTextContrast.foreground(ink, darkest) == ink
    }

    private fun maySetPaint(css: String) = css.contains("background", true) || css.contains("color", true) ||
        css.contains("all", true) || css.contains("--")

    private fun parse(css: String, base: Int): MutableMap<String, Decl> {
        val map = mutableMapOf<String, Decl>()
        for (part in AuthoredNewsletterTheme.split(css, ';')) {
            val k = part.substringBefore(':').trim()
            val name = if (k.startsWith("--")) k else k.lowercase()
            if (name !in props && (!name.startsWith("--") || name.length > 128)) continue
            val raw = part.substringAfter(':', "").trim { it in ReaderBackgroundShorthand.CSS_SPACE }
            if (raw.isEmpty() || raw.length > 4096 && name != "background") continue
            val important = raw.substringAfterLast('!', "").trim { it in ReaderBackgroundShorthand.CSS_SPACE }.equals("important", true)
            val v = Decl(if (important) raw.substringBeforeLast('!').trim { it in ReaderBackgroundShorthand.CSS_SPACE } else raw, base + (if (important) 500000000 else 0), important)
            if (name == "background" || name == "all") {
                val paint = v.copy(shorthand = if (name == "all") ReaderBackgroundShorthand.Unproven
                    else ReaderBackgroundShorthand.parse(v.value))
                put(map, "background-color", paint)
                put(map, "background-image", paint)
            } else put(map, name, v)
        }
        return map
    }
    private fun put(map: MutableMap<String, Decl>, key: String, value: Decl) {
        if ((map[key]?.rank ?: -1) <= value.rank) map[key] = value
    }
    private fun resolve(raw: String, vars: Map<String, String>, depth: Int = 0): String? {
        if (!raw.startsWith("var(", true)) return raw.trim()
        if (depth >= 6 || !raw.endsWith(')')) return null
        val args = raw.substring(4, raw.length - 1)
        val v = vars[args.substringBefore(',').trim()] ?: args.substringAfter(',', "").trim().takeIf { it.isNotEmpty() }
        return v?.let { resolve(it, vars, depth + 1) }
    }
    internal fun argb(input: String?): Int? {
        val v = input?.trim()?.lowercase() ?: return null
        if (v == "transparent") return 0
        if (v.startsWith('#')) {
            val digits = v.drop(1)
            if (digits.length in setOf(4, 8) && digits.all { it in "0123456789abcdef" }) {
                val rgba = if (digits.length == 4) digits.flatMap { listOf(it, it) }.joinToString("") else digits
                return Integer.rotateRight(rgba.toLong(16).toInt(), 8)
            }
        }
        AuthoredNewsletterTheme.color(v)?.let { return it or -0x1000000 }
        val args = rgb.matchEntire(v)?.groupValues?.get(1)?.split(Regex("""[,/\s]+"""))?.filter(String::isNotBlank) ?: return null
        if (args.size !in 3..4) return null
        fun channel(s: String, scale: Double): Int? {
            val n = s.removeSuffix("%").toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            return (n * if (s.endsWith('%')) 2.55 else scale).roundToInt().coerceIn(0, 255)
        }
        val a = if (args.size == 3) 255 else channel(args[3], 255.0) ?: return null
        return (a shl 24) or ((channel(args[0], 1.0) ?: return null) shl 16) or
            ((channel(args[1], 1.0) ?: return null) shl 8) or (channel(args[2], 1.0) ?: return null)
    }
    private fun level(c: Int) = ((c ushr 16 and 255) + (c ushr 8 and 255) + (c and 255)) / 3
    private fun neutral(c: Int): Boolean {
        val r = c ushr 16 and 255
        val g = c ushr 8 and 255
        val b = c and 255
        return maxOf(r, g, b) - minOf(r, g, b) <= 22
    }
    private fun css(c: Int) = "#" + Integer.rotateLeft(c, 8).toUInt().toString(16).padStart(8, '0')
}
