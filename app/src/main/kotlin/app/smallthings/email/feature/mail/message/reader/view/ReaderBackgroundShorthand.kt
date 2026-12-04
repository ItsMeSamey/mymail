package app.smallthings.email.legacy.view

/** Complete, single-layer shorthand facts used by sender paint and forced reader contrast. */
internal sealed interface ReaderBackgroundShorthand {
    data class Solid(val token: String, val argb: Int, val hasRepeat: Boolean) : ReaderBackgroundShorthand
    data class Image(val source: String) : ReaderBackgroundShorthand
    data class Variable(val name: String) : ReaderBackgroundShorthand
    data object Unproven : ReaderBackgroundShorthand

    fun resolved(variables: Map<String, String>): ReaderBackgroundShorthand {
        if (this !is Variable) return this
        val value = variables[name] ?: return Unproven
        // These keywords act on the custom property itself before background substitution.
        if (value.length <= 12 && value.lowercase() in cssWideKeywords) return Unproven
        // An inherited alias was already substituted at its defining element. The merged variable
        // map cannot prove that scope. Only a completely literal replacement is safe here.
        return parse(value) as? Solid ?: Unproven
    }

    companion object {
        private const val NO_REPEAT = "no-repeat"
        private val cssWideKeywords = setOf("initial", "inherit", "unset", "revert", "revert-layer")
        // Each complete keyword below leaves this non-inherited property's color transparent
        // and its image none. Inherit and revert depend on another declaration or element.
        private val bareResets = setOf(
            "none", "initial", "unset", "no-repeat", "repeat", "repeat-x", "repeat-y", "round", "space",
            "scroll", "fixed", "local", "border-box", "padding-box", "content-box",
            "left", "right", "top", "bottom", "center", "0",
        )
        private val variable = Regex("""var\(\s*(--[a-zA-Z0-9_-]{1,96})\s*\)""", RegexOption.IGNORE_CASE)
        private val alphaHex = Regex("""#(?:[0-9a-fA-F]{4}|[0-9a-fA-F]{8})""")
        // The existing channel decoder handles both comma and space RGB. Check its full
        // CSS argument shape first so mixed delimiters cannot certify a sender fill.
        private const val CSS_NUMBER = "[+-]?(?:[0-9]{1,6}(?:\\.[0-9]{1,6})?|\\.[0-9]{1,6})(?:[eE][+-]?[0-9]{1,2})?"
        private val commaRgb = Regex(
            """rgba?\(\s*(?:$CSS_NUMBER\s*,\s*$CSS_NUMBER\s*,\s*$CSS_NUMBER|${CSS_NUMBER}%\s*,\s*${CSS_NUMBER}%\s*,\s*${CSS_NUMBER}%)(?:\s*,\s*(${CSS_NUMBER}%?))?\s*\)""",
            RegexOption.IGNORE_CASE,
        )
        private val spaceRgb = Regex(
            """rgba?\(\s*${CSS_NUMBER}%?\s+${CSS_NUMBER}%?\s+${CSS_NUMBER}%?(?:\s*/\s*(${CSS_NUMBER}%?))?\s*\)""",
            RegexOption.IGNORE_CASE,
        )

        private val gradientName = Regex("""(?:repeating-)?(?:linear|radial|conic)-gradient""", RegexOption.IGNORE_CASE)
        private val loneUrl = Regex("""url\(\s*(?:'[^'\\\r\n\f]*'|"[^"\\\r\n\f]*"|[^\s"'()\\]+)\s*\)""", RegexOption.IGNORE_CASE)

        // Identify one complete image token. Gradient contrast and image fallback stay with
        // the existing paint owners. A trailing layer, color or repeat isn't a lone image.
        private fun loneImage(value: String): Boolean {
            if (value.length !in 5..4096 || value.last() != ')') return false
            if (value.startsWith("url(", true)) return loneUrl.matches(value)
            val open = value.indexOf('(')
            if (open !in 1..25 || !gradientName.matches(value.substring(0, open))) return false
            if ("/*" in value || "*/" in value) return false
            var depth = 1
            for (i in open + 1 until value.lastIndex) {
                when (value[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return false
                    '\'', '"', '\\', '{', '}', ';' -> return false
                }
            }
            return depth == 1
        }

        fun parse(value: String): ReaderBackgroundShorthand {
            if (loneImage(value)) return Image(value)
            if (value.length !in 1..128 || value.any { it !in ' '..'~' && it !in CSS_SPACE }) return Unproven
            if (value.length <= 11 && value.lowercase() in bareResets) return Solid(value, 0, false)
            if (value.startsWith("var(", true)) {
                return variable.matchEntire(value)?.let { Variable(it.groupValues[1]) } ?: Unproven
            }
            val token = when {
                value.length > NO_REPEAT.length && value.endsWith(NO_REPEAT, true) &&
                    value[value.length - NO_REPEAT.length - 1] in CSS_SPACE ->
                    value.dropLast(NO_REPEAT.length).trimEnd { it in CSS_SPACE }
                value.length > NO_REPEAT.length && value.startsWith(NO_REPEAT, true) && value[NO_REPEAT.length] in CSS_SPACE ->
                    value.drop(NO_REPEAT.length).trimStart { it in CSS_SPACE }
                else -> value
            }
            val color = when {
                token.equals("transparent", true) || token.equals("none", true) -> 0
                alphaHex.matches(token) -> AuthoredTextContrast.argb(token)
                token.startsWith("rgb", true) -> {
                    AuthoredNewsletterTheme.color(token)?.or(-0x1000000) ?: run {
                        val match = (if (',' in token) commaRgb else spaceRgb).matchEntire(token) ?: return Unproven
                        val parsed = AuthoredTextContrast.argb(token) ?: return Unproven
                        val alpha = match.groups[1]?.value
                        if (alpha != null && parsed ushr 24 !in 1..254) {
                            val n = alpha.removeSuffix("%").toDouble()
                            val full = if (alpha.endsWith('%')) 100.0 else 1.0
                            if (n > 0 && n < full) return Unproven
                        }
                        parsed
                    }
                }
                else -> AuthoredNewsletterTheme.color(token)?.or(-0x1000000)
            } ?: return Unproven
            return Solid(token, color, token.length != value.length)
        }

        const val CSS_SPACE = " \t\n\r\u000c"
    }
}
