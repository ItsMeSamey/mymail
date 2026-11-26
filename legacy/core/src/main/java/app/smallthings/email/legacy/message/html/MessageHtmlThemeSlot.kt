package app.smallthings.email.legacy.message.html

import app.smallthings.email.compat.html.cleaner.HtmlProcessor

/**
 * A display-only insertion point created by the app after sanitization.
 *
 * Only the empty slot at the start of the generated head is replaced. Sender text elsewhere and
 * previously projected documents remain byte-for-byte unchanged; this never reparses message HTML.
 */
object MessageHtmlThemeSlot {
    private const val START = "<!--smallthings-email-native-defaults-start-->"
    private const val END = "<!--smallthings-email-native-defaults-end-->"
    private const val LOCAL_IMAGES_ONLY = "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">"
    const val HEAD_PREFIX_HTML = START + END
    const val STATUS_COLOR_VARIABLE = "--smallthings-email-generated-status-color"

    fun isGeneratedReaderDocument(html: String): Boolean {
        val head = headContentStart(html) ?: return false
        return html.startsWith(HEAD_PREFIX_HTML, skipWhitespace(html, head))
    }

    fun project(html: String, trustedCss: String): String {
        var start = headContentStart(html) ?: return html
        while (start < html.length && html[start].isWhitespace()) start++
        if (!html.startsWith(HEAD_PREFIX_HTML, start)) return html

        return html.replaceRange(start, start + HEAD_PREFIX_HTML.length, "$START<style>$trustedCss</style>$END")
    }

    /** Project onto one display copy. Author rules follow the low-specificity reader defaults. */
    fun projectReader(html: String, canvasCss: String, generatedCss: () -> String): String =
        projectReader(html, canvasCss, allowRemoteImages = true, generatedCss = generatedCss) ?: html

    /** A null result cannot establish the image policy on a recognized reader head. */
    fun projectReader(
        html: String,
        canvasCss: String,
        allowRemoteImages: Boolean,
        generatedCss: () -> String,
    ): String? {
        val head = headContentStart(html) ?: return null
        val root = html.lastIndexOf("<html", head) + "<html".length
        val slot = skipWhitespace(html, head)
        return buildString(html.length + canvasCss.length + 600) {
            append(html, 0, root)
            append(" data-email-reader")
            append(html, root, head)
            if (!allowRemoteImages) append(LOCAL_IMAGES_ONLY)
            append("<style>").append(canvasCss).append("</style>")
            if (html.startsWith(HEAD_PREFIX_HTML, slot)) {
                append(html, head, slot)
                append(START).append("<style>").append(generatedCss()).append("</style>").append(END)
                append(html, slot + HEAD_PREFIX_HTML.length, html.length)
            } else {
                append(html, head, html.length)
            }
        }
    }

    private fun headContentStart(html: String): Int? {
        // HtmlProcessor also preserves the original document type before its generated shell.
        var rootStart = skipDocumentType(html, skipWhitespace(html, 0))
        if (rootStart < 0) return null
        rootStart = skipWhitespace(html, rootStart)
        var head = when {
            html.startsWith("<html>", rootStart) -> rootStart + "<html>".length
            html.startsWith("<html dir=\"auto\">", rootStart) -> rootStart + "<html dir=\"auto\">".length
            html.startsWith("<html class=\"", rootStart) -> {
                val attribute = rootStart + "<html ".length
                val first = attribute + "class=\"".length
                var offset = first
                while (offset < html.length && offset - attribute < HtmlProcessor.MAX_ROOT_CLASS_ATTRIBUTE_LENGTH &&
                    html[offset] != '"'
                ) {
                    // The sanitizer serializes markup delimiters as entities in attribute values.
                    if (html[offset] == '<' || html[offset] == '>') return null
                    offset++
                }
                if (offset == first || offset - attribute >= HtmlProcessor.MAX_ROOT_CLASS_ATTRIBUTE_LENGTH ||
                    !html.startsWith("\">", offset)
                ) return null
                offset + 2
            }
            else -> return null
        }
        while (head < html.length && html[head].isWhitespace()) head++
        return if (html.startsWith("<head>", head)) head + "<head>".length else null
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
