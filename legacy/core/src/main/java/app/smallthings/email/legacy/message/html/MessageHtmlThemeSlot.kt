package app.smallthings.email.legacy.message.html

/**
 * A display-only insertion point created by the app after sanitization.
 *
 * Only the empty slot at the start of the generated head is replaced. Sender text elsewhere and
 * previously projected documents remain byte-for-byte unchanged; this never reparses message HTML.
 */
object MessageHtmlThemeSlot {
    private const val START = "<!--smallthings-email-native-defaults-start-->"
    private const val END = "<!--smallthings-email-native-defaults-end-->"
    const val HEAD_PREFIX_HTML = START + END
    const val STATUS_COLOR_VARIABLE = "--smallthings-email-generated-status-color"

    fun project(html: String, trustedCss: String): String {
        // HtmlProcessor also preserves the original document type before its generated shell.
        var rootStart = skipDocumentType(html, skipWhitespace(html, 0))
        if (rootStart < 0) return html
        rootStart = skipWhitespace(html, rootStart)
        val root = when {
            html.startsWith("<html>", rootStart) -> "<html>"
            html.startsWith("<html dir=\"auto\">", rootStart) -> "<html dir=\"auto\">"
            else -> return html
        }
        var head = rootStart + root.length
        while (head < html.length && html[head].isWhitespace()) head++
        if (!html.startsWith("<head>", head)) return html

        var start = head + "<head>".length
        while (start < html.length && html[start].isWhitespace()) start++
        if (!html.startsWith(HEAD_PREFIX_HTML, start)) return html

        return html.replaceRange(
            start,
            start + HEAD_PREFIX_HTML.length,
            "$START<style>$trustedCss</style>$END",
        )
    }

    private fun skipWhitespace(html: String, start: Int): Int {
        var offset = start
        while (offset < html.length && html[offset].isWhitespace()) offset++
        return offset
    }

    private fun skipDocumentType(html: String, start: Int): Int {
        val marker = "<!doctype"
        if (!html.regionMatches(start, marker, 0, marker.length, ignoreCase = true)) return start
        var offset = start + marker.length
        if (offset >= html.length || !html[offset].isWhitespace()) return -1

        var quote: Char? = null
        while (offset < html.length) {
            val character = html[offset++]
            if (quote != null) {
                if (character == quote) quote = null
            } else {
                when (character) {
                    '"', '\'' -> quote = character
                    '>' -> return offset
                }
            }
        }
        return -1
    }

}
