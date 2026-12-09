package app.smallthings.email.legacy.view

import app.smallthings.email.backend.MailNativeLibrary
import java.util.IdentityHashMap
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.select.Selector
import org.smallthingz.blitz.ReaderTextContrast
import kotlin.math.roundToInt

internal object AuthoredTextContrast {
    private const val DEFAULT_LINK_MARKER = "data-email-reader-default-link"
    private const val BROWSER_LINK = 0xff0000ee.toInt()

    fun defaultLinkRule(link: Int) =
        ":where(body:not([link]) a[$DEFAULT_LINK_MARKER]:link:not(:active)){color:${css(link)}}"

    internal class Edit(
        private val el: Element,
        private val bg: Int? = null,
        private val fg: Int? = null,
        private val textBacking: Int? = null,
        private val extendedInk: Int? = null,
        val needsInvisibleLayout: Boolean = false,
        val needsDefaultLink: Boolean = false,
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
            if (needsDefaultLink) el.attr(DEFAULT_LINK_MARKER, "")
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
        val hidden: Boolean = false, val adapted: Boolean = false, val button: Boolean = false, val image: String? = null, val invisibleOwner: Element? = null, val readableVisibilityHidden: Boolean = false, val browserBg: Int = bg, val unprovenPaint: Boolean = false, val obscuredImage: Boolean = false)
    private val props = arrayOf("all", "background", "background-image", "background-color", "background-size", "background-repeat", "background-blend-mode", "background-position", "background-position-x", "background-position-y", "color", "display", "visibility", "opacity", "font-size")
    private val selector = Regex("""[a-zA-Z0-9_.*# >+~:\[\]="/-]{1,160}""")
    private val rgb = Regex("""rgba?\(([^)]{1,80})\)""", RegexOption.IGNORE_CASE)
    private const val GRADIENT_NUMBER = """[+-]?(?:[0-9]{1,4}(?:\.[0-9]{1,4})?|\.[0-9]{1,4})"""
    private const val STOP_POSITION = """(?:$GRADIENT_NUMBER%|0)"""
    private val linearDirection = Regex(
        """to\s+(?:(?:left|right)(?:\s+(?:top|bottom))?|(?:top|bottom)(?:\s+(?:left|right))?)|$GRADIENT_NUMBER(?:deg|turn|grad|rad)""",
        RegexOption.IGNORE_CASE,
    )
    private val angleDivision = Regex(
        """calc\(\s*$GRADIENT_NUMBER(?:deg|turn|grad|rad)\s*/\s*($GRADIENT_NUMBER)\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    // AuthoredNewsletterTheme.color accepts exact opaque hex, supported names and legacy integer rgb().
    private val gradientStop = java.util.regex.Pattern.compile(
        """\s*(#[0-9a-f]{3,8}|[a-z]{1,16}|rgb\(\s*[0-9]{1,3}\s*,\s*[0-9]{1,3}\s*,\s*[0-9]{1,3}\s*\))""" +
            """(?:\s+($STOP_POSITION))?(?:\s+($STOP_POSITION))?\s*([,)])""",
        java.util.regex.Pattern.CASE_INSENSITIVE,
    )
    private val gradientShapes = setOf("linear-gradient", "radial-gradient", "conic-gradient")
    // An unpositioned gradient has no natural dimensions. Auto and cover fill its positioning area.
    private val fullTileSizes = setOf("auto", "auto auto", "100%", "100% auto", "auto 100%", "100% 100%", "contain", "cover", "initial", "unset")
    private val normalBlend = setOf("normal", "initial", "unset")
    private val fullRepeat = setOf("repeat", "repeat repeat", "initial", "unset")
    private const val POSITIVE_TILE = """(?:auto|[1-9][0-9]{0,3}(?:%|px))"""
    private val repeatableTile = Regex("""$POSITIVE_TILE(?:\s+$POSITIVE_TILE)?""")
    // A percentage offsets the difference between the positioning area and the image. This is zero for a full-size tile.
    private const val ALIGNED = """(?:left|right|top|bottom|center|0(?:px)?|[+-]?[0-9]{1,3}(?:\.[0-9]{1,3})?%)"""
    private val alignedPosition = Regex("""$ALIGNED(?:\s+$ALIGNED)?""")
    private val visibilityProps = setOf("opacity", "display", "visibility", "font-size")
    private val nonContentTags = setOf("#root", "head", "style", "meta", "title", "link")
    private val inheritedColors = setOf("inherit", "unset", "currentcolor")
    private val buttonTags = setOf("a", "button", "input")
    private val zeroTextSizes = setOf("0", "0px", "0em")
    private const val LIMIT = 48000

    /** Only for a locally owned document about to be simplified into text. */
    fun removeInvisibleContent(doc: Document) {
        plan(doc, doc.getAllElements(), true, -0x1000000, -1, -1, -1, visibilityOnly = true, readable = true)
            .forEach { it.removeFromReadableCopy() }
    }

    fun plan(doc: Document, elements: List<Element>, dark: Boolean, surface: Int, ink: Int, muted: Int, link: Int,
        visibilityOnly: Boolean = false, readable: Boolean = false, buttonPapers: MutableList<Element>? = null): List<Edit> {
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
        val hasBodyLinkColor = doc.body().hasAttr("link")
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
        // Siblings often see the same immutable image source and exact ink during this plan.
        var previousImage: String? = null
        var previousInk = 0
        var previousReadable = false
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
            val explicitInk = parsedColor(explicit)
            val inheritsColor = explicitInk == null && explicit != null && explicit.lowercase() in inheritedColors
            val raw = explicitInk ?: if (name == "a" && el.hasAttr("href") && !inheritsColor) {
                link
            } else parent.sourceInk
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
            // A transparent reset reveals the ancestor's gradient. Any intervening paint
            // with unknown or nonzero coverage invalidates its stop colors for descendants.
            val obscuredImage = if (image != null) gradientTileMayLeaveGaps(rules, vars)
                else activeImage != null && (parent.obscuredImage ||
                    (fillDecl != null || el.hasAttr("bgcolor")) && !provenTransparent(fill, fillDecl, fillPaint, vars))
            val oppositePaper = !unproven && fill != null && fill ushr 24 == 255 && neutral(fill) &&
                (if (dark) level(fill) >= 204 else level(fill) <= 72)
            // The adaptive stylesheet must preserve the same opaque control paper used
            // below when checking its label. Its CSS variables otherwise inherit page paint.
            if (buttonPapers != null && button && !unproven && !incompletePaintRules && activeImage == null &&
                fill != null && fill ushr 24 == 255 && AuthoredNewsletterTheme.paper(fill)
            ) buttonPapers.add(el)
            val paper = oppositePaper && !button && image == null
            // Change only a proven neutral fallback. A blending image would take its colors from that fill.
            val exposedPaper = oppositePaper && image != null && obscuredImage && !incompletePaintRules &&
                fillDecl != null && ("background-blend-mode" !in rules || prop("background-blend-mode")?.lowercase() in normalBlend) &&
                provenFallback(fill, fillDecl, fillPaint, vars) && opaqueGradientStops(image) != null
            val bg = if (paper || exposedPaper) surface else if (fill == null) parent.bg else ReaderTextContrast.over(fill, parent.bg)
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
            val gradientReadable = visible && !unproven && !obscuredImage && activeImage != null &&
                if (activeImage === previousImage && target == previousInk) previousReadable else {
                    previousImage = activeImage
                    previousInk = target
                    previousReadable = safeGradient(activeImage, target)
                    previousReadable
                }
            val guarded = if (!visible || gradientReadable) target else ReaderTextContrast.foreground(target, bg)
            val matte = name == "img" && adapted && fill == null && (el.attr("src").startsWith("cid:", true) ||
                el.attr("alt").contains("logo", true) || el.attr("height").toIntOrNull()?.let { it in 1..96 } == true)
            val old = if (inheritsColor || explicit.isNullOrBlank() && name != "a") parent.ink else raw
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
            val fillEdit = when { paper || exposedPaper -> surface; matte -> if (dark) 0xffffffff.toInt() else 0xff171717.toInt(); else -> null }
            // Chromium can paint LinkText on a dark authored island even when the window
            // prefers dark. Recover the projected link role only on a proven shared paper.
            val needsDefaultLink = name == "a" && el.hasAttr("href") && explicit.isNullOrBlank() &&
                !hasBodyLinkColor && !unproven && activeImage == null && bg == browserBg &&
                ReaderTextContrast.foreground(BROWSER_LINK, bg) != BROWSER_LINK
            if (fillEdit != null || needsInk || backing != null || extendedInk != null || needsDefaultLink) {
                val localInk = if (unproven && backing != null) effective else null
                val applied = if (localInk == null && (needsInk || backing != null)) effective else null
                edits += Edit(el, fillEdit, applied, backing, extendedInk,
                    fillImportant = !qualifiedShorthand || fillDecl?.important == true,
                    inkImportant = !qualifiedShorthand || rules["color"]?.important == true,
                    localInk = localInk, needsDefaultLink = needsDefaultLink)
            }
            contexts[el] = Context(bg, raw, if (!unproven && (needsInk || backing != null)) effective else old, vars,
                adapted = adapted, button = button, image = activeImage, browserBg = browserBg, unprovenPaint = unproven, obscuredImage = obscuredImage)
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

    private fun gradientTileMayLeaveGaps(rules: Map<String, Decl>, variables: Map<String, String>): Boolean {
        val size = rules["background-size"]
        val x = rules["background-position-x"]
        val y = rules["background-position-y"]
        if (size == null && x == null && y == null) return false
        fun modeledReset(decl: Decl) = decl.shorthand?.resolved(variables)?.let { it !== ReaderBackgroundShorthand.Unproven } == true
        fun aligned(decl: Decl?) = decl == null || modeledReset(decl) ||
            decl.shorthand == null && resolve(decl.value, variables)?.lowercase()?.let(alignedPosition::matches) == true
        val value = when {
            size == null || modeledReset(size) -> "auto"
            size.shorthand != null -> return true
            else -> resolve(size.value, variables)?.lowercase() ?: return true
        }
        val fullSize = value in fullTileSizes
        if (fullSize && aligned(x) && (x === y || aligned(y))) return false
        val repeat = rules["background-repeat"]
        val tilesBothAxes = when {
            repeat == null || repeat.shorthand is ReaderBackgroundShorthand.Image -> true
            repeat.shorthand != null -> false
            else -> resolve(repeat.value, variables)?.lowercase() in fullRepeat
        }
        return !tilesBothAxes || !fullSize && !repeatableTile.matches(value)
    }

    private fun provenFallback(
        fill: Int?, declaration: Decl, shorthand: ReaderBackgroundShorthand?, variables: Map<String, String>,
    ): Boolean {
        val paint = shorthand ?: ReaderBackgroundShorthand.parse(declaration.value).resolved(variables)
        return paint is ReaderBackgroundShorthand.Solid && paint.argb == fill && paint.argb ushr 24 == 255
    }

    private fun provenTransparent(
        fill: Int?, declaration: Decl?, shorthand: ReaderBackgroundShorthand?, variables: Map<String, String>,
    ): Boolean {
        if (fill?.ushr(24) != 0 || declaration == null) return false
        // A parsed solid shorthand has already passed the exact-alpha and variable checks.
        // Recheck bare longhand colors so an alpha rounded to zero cannot certify a clear layer.
        val paint = shorthand ?: ReaderBackgroundShorthand.parse(declaration.value).resolved(variables)
        return paint is ReaderBackgroundShorthand.Solid && paint.argb ushr 24 == 0
    }

    private fun opaqueGradientStops(image: String): List<Int>? {
        if (image.length > 1024 || !image.endsWith(')')) return null
        if (image.any { it !in ' '..'~' && it !in "\t\n\r\u000c" }) return null
        val open = image.indexOf('(')
        if (open < 0) return null
        val shape = image.substring(0, open).lowercase().removePrefix("repeating-")
        if (shape !in gradientShapes) return null
        var start = open + 1
        if (shape == "linear-gradient") {
            val comma = image.indexOf(',', start)
            if (comma < 0) return null
            val direction = image.substring(start, comma).trim()
            val divisor = angleDivision.matchEntire(direction)?.groupValues?.get(1)?.toDouble()
            if (linearDirection.matches(direction) || divisor != null && divisor != 0.0) start = comma + 1
        }
        // Consume at most sixteen complete stops, even when many labels share an inherited image declaration.
        val matcher = gradientStop.matcher(image)
        val stops = ArrayList<Int>(4)
        while (stops.size < 16) {
            if (!matcher.region(start, image.length).lookingAt()) return null
            val literal = AuthoredNewsletterTheme.color(matcher.group(1)) ?: return null
            if (shape == "conic-gradient" && (matcher.group(2) == "0" || matcher.group(3) == "0")) return null
            stops.add(literal or -0x1000000)
            start = matcher.end()
            if (image[start - 1] == ')') break
        }
        if (start != image.length || stops.size < 2) return null
        return stops
    }

    private fun safeGradient(image: String, ink: Int): Boolean {
        // Composited translucent ink varies with the backing, even between ordered color channels.
        if (ink ushr 24 != 255) return false
        val stops = opaqueGradientStops(image) ?: return false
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

    private external fun declarationRanges(css: String): IntArray?

    // Native offsets are UTF-16 indices into this exact CSS string. Do not
    // split on semicolons in quoted strings or nested function arguments.
    private fun paintRanges(css: String): IntArray? {
        if (css.isEmpty()) return null
        MailNativeLibrary.load()
        return declarationRanges(css)
    }

    private inline fun visitPaint(css: String, ranges: IntArray, visit: (String, Int, Int, Boolean) -> Unit) {
        var at = 0
        while (at < ranges.size) {
            val key = ranges[at]
            val name = if (key < 0) props[key.inv()] else css.substring(key, ranges[at + 1])
            val location = ranges[at + 2]
            visit(name, if (location < 0) location.inv() else location, ranges[at + 3], location < 0)
            at += 4
        }
    }

    // Unlike contrast resolution, author-paper inference requires a single
    // declaration. A reset, another foreground or competing background may
    // change its meaning. Do not guess if the native value limit was exceeded.
    fun singlePaperPaint(css: String, background: Boolean): String? {
        val property = if (background) "background-color" else "color"
        if (css.length > 4096 || !css.contains(property, true) || '\\' in css || "/*" in css) return null
        val ranges = paintRanges(css) ?: return null
        var value: String? = null
        visitPaint(css, ranges) { name, begin, end, important ->
            if (name == property) {
                if (value != null || background && important) return null
                value = css.substring(begin, end)
            } else if (name == "all" || background && (name == "color" || name.startsWith("background"))) return null
        }
        return value
    }

    private fun parse(css: String, base: Int): Map<String, Decl> {
        val ranges = paintRanges(css) ?: return emptyMap()
        val map = mutableMapOf<String, Decl>()
        visitPaint(css, ranges) { name, begin, end, important ->
            val v = Decl(css.substring(begin, end), base + (if (important) 500000000 else 0), important)
            if (name == "background" || name == "all") {
                if (name == "all") put(map, "background-blend-mode", v)
                val paint = v.copy(shorthand = if (name == "all") ReaderBackgroundShorthand.Unproven
                    else ReaderBackgroundShorthand.parse(v.value))
                put(map, "background-color", paint)
                put(map, "background-image", paint)
                put(map, "background-size", paint)
                put(map, "background-repeat", paint)
                put(map, "background-position-x", paint)
                put(map, "background-position-y", paint)
            } else if (name == "background-position") {
                put(map, "background-position-x", v)
                put(map, "background-position-y", v)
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
