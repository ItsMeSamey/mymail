package app.smallthings.email.legacy.view

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnstyledLinkContrastTest {
    @Test
    fun bareLinkGetsTheProjectedRoleOnlyWhereTheDefaultBrowserInkFails() {
        val link = 0xffd0bcff.toInt()
        val html = """<html><head><style>a.brand {color:#b1efcc}</style></head><body><table><tr>
            <td style="background-color:#080808"><a href="#bare"><b>Details</b></a></td>
            <td style="background-color:#080808"><a href="#brand" class="brand">Brand</a></td>
            <td style="background-color:#080808"><a href="#inline" style="color:#bdffc0">Help</a></td>
            <td style="background-color:#eee"><a href="#readable">Info</a></td>
            </tr></table></body></html>"""
        fun project(source: String, original: Boolean) = Jsoup.parse(
            AuthoredNewsletterTheme.project(source, true, 0xff141218.toInt(), -1, -1, link, original),
        )
        val marker = "data-email-reader-default-link"
        val match = project(html, false)
        assertEquals(listOf("#bare"), match.select("a[$marker]").eachAttr("href"))
        val sheet = match.select("style").joinToString { it.data() }
        assertTrue(sheet.contains(":where(body:not([link]) a[$marker]:link:not(:active)){color:#d0bcffff}"))
        val solid = project("""<p style="background-color:#080808"><a href="#only">Only link</a></p>""", false)
        assertTrue(solid.selectFirst("a")!!.hasAttr(marker))
        assertTrue(!solid.body().hasAttr("data-email-reader-adaptive-paper"))
        assertTrue(project(html, true).select("a[$marker]").isEmpty())
        assertTrue(project(html.replace("<body>", "<body link='#baffba'>"), false).select("a[$marker]").isEmpty())
    }
}
