package app.smallthings.email.legacy.view

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.jsoup.Jsoup
import org.junit.Test

class ReaderContrastContextTest {
    private fun applyEdits(html: String) = Jsoup.parse(html).also { doc ->
        AuthoredTextContrast.plan(
            doc, doc.getAllElements(), dark = true, surface = 0xff202020.toInt(), ink = -1,
            muted = 0xffcccccc.toInt(), link = 0xffccddff.toInt(),
        ).forEach { it.apply() }
    }

    @Test
    fun directTextDistinguishesAMixedCellFromALinkButton() {
        val doc = applyEdits(
            """<table><tr>
                <td id="button" bgcolor="white"> <!-- padding --> <a href="#button">Open</a> </td>
                <td id="mixed" bgcolor="white"> <!-- padding --> Order <a href="#mixed">Open</a> </td>
            </tr></table>""",
        )
        assertThat(doc.getElementById("button")!!.attr("style").contains("background-color:")).isFalse()
        assertThat(doc.getElementById("mixed")!!.attr("style").contains("background-color:#202020ff !important")).isTrue()
        assertThat(doc.select("a").map { it.attr("href") }).isEqualTo(listOf("#button", "#mixed"))
    }

    @Test
    fun repeatedVariableSpellingUsesEachAncestorsResolvedColor() {
        val doc = applyEdits(
            """<div style="background-color:#801020;--ink:#801020">
                   <span id="dim" style="color:var(--ink)">Order</span></div>
               <div style="background-color:#801020;--ink:white">
                   <span id="clear" style="color:var(--ink)">Order</span></div>""",
        )
        assertThat(doc.getElementById("dim")!!.attr("style").contains("!important")).isTrue()
        assertThat(doc.getElementById("clear")!!.attr("style")).isEqualTo("color:var(--ink)")
    }
}
