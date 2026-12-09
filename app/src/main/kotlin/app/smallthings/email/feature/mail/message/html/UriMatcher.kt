package app.smallthings.email.legacy.message.html

object UriMatcher {
    // Group 1 begins at the scheme (not the separator); group 2 selects the HTTP-style parser.
    private val URI_SCHEME = Regex("""(?:^|[\s(<])((https?|rtsp):|(?:mailto|matrix|xmpp):)""", RegexOption.IGNORE_CASE)

    private fun endOfUri(text: CharSequence, match: MatchResult, start: Int): Int? =
        if (match.groups[2] != null) HttpUriParser.endOfUri(text, start) else GenericUriParser.endOfUri(text, start)

    internal fun <T> findUris(text: CharSequence, range: (Int, Int) -> T): List<T> = buildList {
        for (match in URI_SCHEME.findAll(text)) {
            val start = match.groups[1]!!.range.first
            val end = endOfUri(text, match, start) ?: continue
            add(range(start, end))
        }
    }

    fun isValidUri(text: CharSequence): Boolean {
        val match = URI_SCHEME.matchAt(text, 0) ?: return false
        return match.groups[1]!!.range.first == 0 && endOfUri(text, match, 0) == text.length
    }
}
