package app.smallthings.email.compat.html.cleaner

import java.util.regex.Pattern

/** Recognize ordinary HTTP(S) background declarations when checking image consent. */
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
}
