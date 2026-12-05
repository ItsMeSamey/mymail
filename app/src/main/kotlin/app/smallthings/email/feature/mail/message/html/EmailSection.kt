package app.smallthings.email.legacy.message.html

/**
 * A view of the UTF-16 spans belonging to one quote depth in a plain text message.
 * All sections produced by [EmailSectionExtractor] share one array of (depth, start, end) triples.
 */
class EmailSection internal constructor(
    private val text: String,
    val quoteDepth: Int,
    private val spans: IntArray,
    private val first: Int,
    private val limit: Int,
) : CharSequence {
    override val length = (first until limit step 3).sumOf { spans[it + 2] - spans[it + 1] }

    override fun get(index: Int): Char {
        require(index in 0 until length) { "index: $index; length: $length" }
        var offset = index
        for (i in first until limit step 3) {
            val start = spans[i + 1]
            val size = spans[i + 2] - start
            if (offset < size) return text[start + offset]
            offset -= size
        }
        throw AssertionError()
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
        require(startIndex in 0 until length) { "startIndex: $startIndex; length: $length" }
        require(endIndex in startIndex..length) { "endIndex: $endIndex; length: $length" }
        if (startIndex == endIndex) return ""
        if (startIndex == 0 && endIndex == length) return this
        return buildString(endIndex - startIndex) {
            var offset = 0
            for (i in first until limit step 3) {
                val start = spans[i + 1]
                val size = spans[i + 2] - start
                if (offset + size > startIndex) {
                    append(text, start + maxOf(0, startIndex - offset), start + minOf(size, endIndex - offset))
                }
                offset += size
                if (offset >= endIndex) break
            }
        }
    }

    override fun toString() = buildString(length) {
        for (i in first until limit step 3) append(text, spans[i + 1], spans[i + 2])
    }

    class Builder(val text: String, val quoteDepth: Int) {
        private val segments = mutableListOf<IntRange>()
        private var indent = Int.MAX_VALUE
        val hasSegments get() = segments.isNotEmpty()

        fun addSegment(leadingSpaces: Int, startIndex: Int, endIndex: Int): Builder {
            indent = minOf(indent, leadingSpaces)
            addBlankSegment(startIndex, endIndex)
            return this
        }

        fun addBlankSegment(startIndex: Int, endIndex: Int) {
            segments.add(startIndex until endIndex)
        }

        fun build(): EmailSection {
            val spans = IntArray(3 * segments.size)
            segments.forEachIndexed { index, segment ->
                val end = segment.last + 1
                val start = if (indent == 0 || indent == Int.MAX_VALUE) segment.first else {
                    val newline = if (text[end - 1] == '\n') 1 else 0
                    minOf(segment.first + indent, end - newline)
                }
                spans[index * 3] = quoteDepth
                spans[index * 3 + 1] = start
                spans[index * 3 + 2] = end
            }
            return EmailSection(text, quoteDepth, spans, 0, spans.size)
        }
    }
}
