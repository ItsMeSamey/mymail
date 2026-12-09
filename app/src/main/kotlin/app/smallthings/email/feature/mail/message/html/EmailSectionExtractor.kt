package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary
import java.nio.CharBuffer

/** Emit consecutive sections from the Rust scanner. Ranges are UTF-16 indices into the original message. */
internal object EmailSectionExtractor {
    fun forEach(text: String, emit: (Int, CharSequence) -> Unit) {
        if ('>' !in text) {
            emit(0, text)
            return
        }
        MailNativeLibrary.load()
        val spans = sectionSpans(text)
        var first = 0
        while (first < spans.size) {
            val depth = spans[first]
            var end = first + 3
            while (end < spans.size && spans[end] == depth) end += 3
            emit(depth, sectionText(text, spans, first, end))
            first = end
        }
    }

    internal fun sectionText(text: String, spans: IntArray, first: Int, end: Int): CharSequence {
        if (end == first + 3) {
            val start = spans[first + 1]
            val limit = spans[first + 2]
            return if (start == 0 && limit == text.length) text else CharBuffer.wrap(text, start, limit)
        }
        // Quote prefixes separate these slices in the source. The existing URI
        // matcher and HTML writer need random access to the joined UTF-16 text.
        var length = 0
        for (i in first until end step 3) length += spans[i + 2] - spans[i + 1]
        return buildString(length) {
            for (i in first until end step 3) append(text, spans[i + 1], spans[i + 2])
        }
    }

    @JvmStatic private external fun sectionSpans(text: String): IntArray
}
