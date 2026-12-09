package app.smallthings.email.legacy.message.html

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import org.junit.Test

class EmailSectionTest {
    @Test
    fun charAt() {
        assertThat("[a]".asEmailSection()[0]).isEqualTo('a')
        assertThat(".[a]".asEmailSection()[0]).isEqualTo('a')
        assertThat("[a].".asEmailSection()[0]).isEqualTo('a')
        assertThat("[ a]".asEmailSection()[0]).isEqualTo('a')
        assertThat("[abc]".asEmailSection()[0]).isEqualTo('a')

        assertThat("[a][b]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[a][bc]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[ab]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[ab][c]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[a][b][c]".asEmailSection()[1]).isEqualTo('b')
        assertThat(".[a][b][c]".asEmailSection()[1]).isEqualTo('b')
        assertThat(".[a].[b][c]".asEmailSection()[1]).isEqualTo('b')
        assertThat(".[a].[b].[c]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[ a][ b][ c]".asEmailSection()[1]).isEqualTo('b')
        assertThat("[a]..[bc]".asEmailSection()[1]).isEqualTo('b')

        assertThat("[abc]".asEmailSection()[2]).isEqualTo('c')
        assertThat("[ab][c]".asEmailSection()[2]).isEqualTo('c')
        assertThat("[a][bc]".asEmailSection()[2]).isEqualTo('c')
        assertThat("[a][b][c]".asEmailSection()[2]).isEqualTo('c')
        assertThat(".[a].[b].[c].".asEmailSection()[2]).isEqualTo('c')
        assertThat("[  a][  b][  c]".asEmailSection()[2]).isEqualTo('c')
    }

    @Test
    fun length() {
        assertThat("[]".asEmailSection().length).isEqualTo(0)
        assertThat("...[]...".asEmailSection().length).isEqualTo(0)
        assertThat("[  ]".asEmailSection().length).isEqualTo(0)
        assertThat("[ ][  ]".asEmailSection().length).isEqualTo(1)
        assertThat("[One]".asEmailSection().length).isEqualTo(3)
        assertThat("[One][Two]".asEmailSection().length).isEqualTo(6)
    }

    @Test
    fun subSequence() {
        val section = "[ One][ Two][ Three]".asEmailSection()

        assertThat(section.subSequence(0, 11)).isSameInstanceAs(section)
        assertThat(section.subSequence(0, 3).asString()).isEqualTo("One")
        assertThat(section.subSequence(0, 2).asString()).isEqualTo("On")
        assertThat(section.subSequence(1, 3).asString()).isEqualTo("ne")
        assertThat(section.subSequence(1, 2).asString()).isEqualTo("n")
        assertThat(section.subSequence(0, 4).asString()).isEqualTo("OneT")
        assertThat(section.subSequence(1, 4).asString()).isEqualTo("neT")
        assertThat(section.subSequence(1, 6).asString()).isEqualTo("neTwo")
        assertThat(section.subSequence(1, 7).asString()).isEqualTo("neTwoT")
        assertThat(section.subSequence(1, 11).asString()).isEqualTo("neTwoThree")
        assertThat(section.subSequence(3, 11).asString()).isEqualTo("TwoThree")
        assertThat(section.subSequence(4, 11).asString()).isEqualTo("woThree")
        assertThat(section.subSequence(4, 9).asString()).isEqualTo("woThr")
        assertThat(section.subSequence(6, 9).asString()).isEqualTo("Thr")
        assertThat(section.subSequence(7, 10).asString()).isEqualTo("hre")
        assertThat(section.subSequence(6, 11).asString()).isEqualTo("Three")
    }

    private fun CharSequence.asString() = StringBuilder(length).apply {
        this@asString.forEach { append(it) }
    }.toString()

    @Test
    fun noQuoteBorrowsOriginalText() {
        val text = "Unquoted: 😄\n".repeat(3)
        val section = buildList {
            EmailSectionExtractor.forEach(text) { _, content -> add(content) }
        }.single()
        assertThat(section.toString()).isSameInstanceAs(text)
        assertThat(section.subSequence(0, text.length)).isSameInstanceAs(section)
    }

    @Test
    fun sliceBoundsAndUtf16UnitsStayLocalToSection() {
        val text = "a\uD800X\uDC00z"
        val spans = intArrayOf(2, 1, 2, 2, 3, 4)
        val split = EmailSectionExtractor.sectionText(text, spans, 0, spans.size)
        val single = EmailSectionExtractor.sectionText(text, spans, 3, spans.size)
        assertThat(split.toString()).isEqualTo("\uD800\uDC00")
        assertThat(split[0]).isEqualTo('\uD800')
        assertThat(single[0]).isEqualTo('\uDC00')
        assertThat(runCatching { single[1] }.exceptionOrNull() is IndexOutOfBoundsException).isEqualTo(true)
        assertThat(split.subSequence(2, 2).toString()).isEqualTo("")
        assertThat(single.subSequence(1, 1).toString()).isEqualTo("")
        assertThat(runCatching { split.subSequence(2, 3) }.exceptionOrNull() is IndexOutOfBoundsException).isEqualTo(true)
    }

    private fun String.asEmailSection(): CharSequence {
        // Brackets delineate source segments in these indexing fixtures. Rust ordinarily
        // supplies the trimmed ranges; build them here to test the Android view alone.
        val ranges = Regex("""\[[^\]]*]""").findAll(this).map { (it.range.first + 1) until it.range.last }.toList()
        val indent = ranges.minOf { range -> range.takeWhile { this[it] == ' ' }.size }
        val spans = IntArray(3 * ranges.size)
        for ((i, range) in ranges.withIndex()) {
            spans[3 * i + 1] = range.first + indent
            spans[3 * i + 2] = range.last + 1
        }
        return EmailSectionExtractor.sectionText(this, spans, 0, spans.size)
    }
}
