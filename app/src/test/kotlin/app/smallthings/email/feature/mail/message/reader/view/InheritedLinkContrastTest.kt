package app.smallthings.email.legacy.view

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.smallthingz.blitz.ReaderTextContrast

class InheritedLinkContrastTest {
    @Test
    fun linkWithItsOwnBackingInheritsThePaintedParentColorUntilCorrected() {
        val paper = 0xffffffff.toInt()
        val ink = 0xff101010.toInt()
        val source = """<html><body><p style="color:#fafafa;background-color:white">Booking
            <a href="#change" style="background-color:#444;--copy:inherit;color:var(--copy)"><b>Change</b></a>
            </p></body></html>"""
        val match = Jsoup.parse(AuthoredNewsletterTheme.project(source, false, paper, ink, ink, 0xff0055aa.toInt()))
        val parent = match.selectFirst("p")!!
        assertEquals("#767676ff", parent.attr("style").substringAfterLast("color:").substringBefore(' '))
        assertEquals("#fafafaff", parent.selectFirst("b")!!.attr("style").substringAfterLast("color:").substringBefore(' '))
    }

    @Test
    fun inheritedLinkInkIsCheckedAgainstItsCellAndTheDefaultLinkKeepsItsOwnColor() {
        val white = 0xffffffff.toInt()
        val black = 0xff000000.toInt()
        for (dark in listOf(false, true)) {
            val paper = if (dark) black else white
            val faint = if (dark) 0xff080808.toInt() else 0xfffafafa.toInt()
            val readable = if (dark) white else black
            fun rgb(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
            for (keyword in listOf("inherit", "unSet", "currentColor")) {
                val source = """<html><body><table><tr>
                    <td style="background-color:${rgb(paper)};color:${rgb(faint)}"><a href="#change" style="color:$keyword"><b>Change booking</b></a></td>
                    <td style="background-color:${rgb(paper)};color:${rgb(readable)}"><a href="#keep" style="color:$keyword">Keep booking</a></td>
                    <td style="background-color:${rgb(paper)};color:${rgb(faint)}"><a href="#default">Details</a></td>
                    </tr></table></body></html>"""
                val match = Jsoup.parse(AuthoredNewsletterTheme.project(source, dark, paper, readable, readable, readable))
                val repaired = match.selectFirst("a[href=#change] b")!!
                val expected = rgb(ReaderTextContrast.foreground(faint, paper)) + "ff"
                assertEquals(expected, repaired.attr("style").substringAfterLast("color:").substringBefore(' '))
                assertFalse(match.selectFirst("a[href=#keep]")!!.attr("style").contains("!important"))
                assertFalse(match.selectFirst("a[href=#default]")!!.hasAttr("style"))
                val original = Jsoup.parse(AuthoredNewsletterTheme.project(source, dark, paper, readable, readable, readable, true))
                assertFalse(original.selectFirst("a[href=#change] b")!!.hasAttr("style"))
            }
        }
    }
}
