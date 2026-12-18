package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary

object UriMatcher {
    init { MailNativeLibrary.load() }

    private external fun ranges(text: String): IntArray

    internal fun <T> findUris(text: CharSequence, range: (Int, Int) -> T): List<T> = buildList {
        val pairs = ranges(text.toString())
        for (i in pairs.indices step 2) add(range(pairs[i], pairs[i + 1]))
    }

    internal fun endOfUri(text: CharSequence, startPos: Int): Int? {
        require(startPos in text.indices) { "Invalid 'startPos' value" }
        val pairs = ranges(text.toString())
        for (i in pairs.indices step 2) if (pairs[i] == startPos) return pairs[i + 1]
        return null
    }

    fun isValidUri(text: CharSequence): Boolean = text.isNotEmpty() && endOfUri(text, 0) == text.length
}
