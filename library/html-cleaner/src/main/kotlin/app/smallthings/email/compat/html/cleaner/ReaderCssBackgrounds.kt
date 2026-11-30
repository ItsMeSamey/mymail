package app.smallthings.email.compat.html.cleaner

import java.util.regex.Pattern

/** Ordinary HTTP(S) background URL declarations shared by image consent and selected projection. */
object ReaderCssBackgrounds {
    // Skip CSS comments and quoted strings before recognizing a property boundary.
    private val tokens = Pattern.compile(
        """/\*.*?(?:\*/|\z)|"(?:\\.|[^"\\])*+(?:"|\z)|'(?:\\.|[^'\\])*+(?:'|\z)|""" +
            """(?:^|[;{])\s*background(?:-image)?\s*:\s*(?:[-#\w.%]+\s+)?""" +
            """(url\(\s*['"]?(https?://[^\s'"()]+)['"]?\s*\))""",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL,
    )

    @JvmStatic
    fun hasRemoteUrl(css: String): Boolean {
        if (!css.contains("url(", ignoreCase = true)) return false
        val matches = tokens.matcher(css)
        while (matches.find()) if (matches.start(1) >= 0) return true
        return false
    }

    /** Complete function and URL positions in decoded CSS. Keep unfamiliar escaping with the sender. */
    internal fun visit(css: String, visit: (Int, Int, Int, Int) -> Unit) {
        if (!css.contains("url(", ignoreCase = true)) return
        val matches = tokens.matcher(css)
        while (matches.find()) {
            if (matches.start(1) < 0) continue
            val start = matches.start(2)
            val end = matches.end(2)
            val before = css[start - 1].takeIf { it == '"' || it == '\'' }
            val after = css[end].takeIf { it == '"' || it == '\'' }
            if (before == after && (start until end).none { css[it] == '\\' || css[it].isISOControl() }) {
                visit(matches.start(1), start, end, matches.end(1))
            }
        }
    }
}
