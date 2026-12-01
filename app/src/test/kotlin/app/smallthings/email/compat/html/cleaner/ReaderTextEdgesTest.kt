package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.jsoup.Jsoup
import org.junit.Test

class ReaderTextEdgesTest {
    private val marker = "data-email-reader-text-edge"
    private val processor = HtmlProcessor(setOf("mail"), object : HtmlHeadPrefixProvider {
        override val headHtml = ""
        override val headPrefixHtml = "<!--reader-->"
    })

    private fun edges(body: String, css: String = "") = Jsoup.parse(processor.processForDisplay(
        "<html><head><style>$css</style></head><body>$body</body></html>",
    )).select("[$marker]").associate { it.id() to it.attr(marker) }

    @Test fun nestedTextSharesOnlyFlushSidesAndPreservesEdgeArtwork() {
        val table = """<table width="100%" cellspacing="0" cellpadding="0"><tr><td>
            <table class="edition" cellspacing="0" cellpadding="0">
            <tr><td><img width="100%" src="cid:hero"></td></tr>
            <tr><td><p id="lead">Your <b>report</b></p></td></tr>
            <tr><td class="spaced"><p id="next">More</p></td></tr>
            </table></td></tr></table>"""
        val css = ".edition{width:100%}.spaced{padding-left:24px}"
        assertThat(edges(table, css)).isEqualTo(mapOf("lead" to "both", "next" to "right"))
        assertThat(edges(table, "$css body.mail{padding:0 20px}")).isEqualTo(emptyMap())
        assertThat(edges(table, "$css @media(max-width:480px){.spaced{padding:20px}}")).isEqualTo(mapOf("lead" to "both"))
    }

    @Test fun onlyExteriorColumnSidesGetInsetsInTheRowDirection() {
        for ((direction, expected) in listOf(
            "ltr" to mapOf("first" to "left", "last" to "right"),
            "rtl" to mapOf("first" to "right", "last" to "left"),
        )) {
            val row = """<table dir="$direction" width="100%" cellspacing="0" cellpadding="0"><tr>
                <td id="first">First</td><td>Middle</td><td id="last">Last</td></tr></table>"""
            assertThat(edges(row)).isEqualTo(expected)
        }
    }

    @Test fun rowSpansAndShortRowsDoNotExposeInteriorCellEdges() {
        val html = """<table width="100%" cellspacing="0" cellpadding="0"><tr><td rowspan="2" id="a">A</td>
            <td colspan="2" id="b">B</td></tr><tr><td id="middle">C</td><td id="d">D</td></tr>
            <tr><td id="short">E</td></tr></table>"""
        assertThat(edges(html)).isEqualTo(mapOf("a" to "left", "b" to "right", "d" to "right", "short" to "left"))
    }

    @Test fun directBodyTextKeepsTheAuthoredSideOfAnImportantReset() {
        val source = """<html><head></head><body style="padding:0 24px 0 0!important">Hello <b>reader</b></body></html>"""
        val body = Jsoup.parse(processor.processForDisplay(source)).body()
        assertThat(body.attr(marker)).isEqualTo("left")
        assertThat(body.attr("style").substringBefore(";padding-left:")).isEqualTo("padding:0 24px 0 0!important")
    }

    @Test fun authoredQuoteAndNarrowCardsKeepTheirOwnInsets() {
        val html = """<p id="start">Intro</p><blockquote style="margin:0 24px">Reply</blockquote>
            <table width="280"><tr><td>Card</td></tr></table><p id="end">End</p>"""
        assertThat(edges(html)).isEqualTo(mapOf("start" to "both", "end" to "both"))
    }
}
