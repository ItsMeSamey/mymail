package app.smallthings.email.feature.mcp.backend

/** Offsets and limits count Unicode code points, never UTF-16 code units or UTF-8 bytes. */
internal object MailTextPages {
    data class Page(val text: String, val nextOffset: Int?)

    fun page(text: String, offset: Int, limit: Int): Page {
        requireUnicode(text)
        if (offset < 0 || limit !in 1..8192) throw MailBackendException("invalid_page")
        val total = text.codePointCount(0, text.length)
        if (offset > total) throw MailBackendException("invalid_offset")
        val count = minOf(limit, total - offset)
        val start = text.offsetByCodePoints(0, offset)
        val end = text.offsetByCodePoints(start, count)
        val next = offset + count
        return Page(text.substring(start, end), next.takeIf { it < total })
    }

    fun requireUnicode(text: String) {
        var index = 0
        while (index < text.length) {
            val character = text[index]
            when {
                Character.isHighSurrogate(character) -> {
                    if (index + 1 >= text.length || !Character.isLowSurrogate(text[index + 1])) {
                        throw MailBackendException("invalid_unicode")
                    }
                    index += 2
                }
                Character.isLowSurrogate(character) -> throw MailBackendException("invalid_unicode")
                else -> index++
            }
        }
    }
}
