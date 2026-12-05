package app.smallthings.email.legacy.message.html

/** A constant-time UTF-16 view of the text at one quote depth. */
class EmailSection internal constructor(
    private val text: String,
    val quoteDepth: Int,
    private val start: Int = 0,
    override val length: Int = text.length,
) : CharSequence {
    override fun get(index: Int): Char {
        require(index in 0 until length) { "index: $index; length: $length" }
        return text[start + index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
        require(startIndex in 0 until length) { "startIndex: $startIndex; length: $length" }
        require(endIndex in startIndex..length) { "endIndex: $endIndex; length: $length" }
        if (startIndex == endIndex) return ""
        if (startIndex == 0 && endIndex == length) return this
        return text.substring(start + startIndex, start + endIndex)
    }

    override fun toString(): String = if (start == 0 && length == text.length) text else text.substring(start, start + length)

    companion object {
        internal fun fromSpans(text: String, quoteDepth: Int, spans: IntArray, first: Int, limit: Int): EmailSection {
            val start = spans[first + 1]
            if (limit == first + 3) return EmailSection(text, quoteDepth, start, spans[first + 2] - start)

            // Each subsequent quoted line omits its quote prefix. Flatten that group once,
            // not on every lookup by the URI matcher, regular expressions, and HTML writer.
            var length = 0
            for (i in first until limit step 3) length += spans[i + 2] - spans[i + 1]
            val joined = buildString(length) {
                for (i in first until limit step 3) append(text, spans[i + 1], spans[i + 2])
            }
            return EmailSection(joined, quoteDepth)
        }
    }
}
