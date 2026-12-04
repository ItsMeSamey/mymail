package app.smallthings.email.legacy.view

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ProtectedButtonPaperTest {
    @Test
    fun adaptiveStylesPreserveTheProvenButtonPaperUsedForContrast() {
        val html = """<html><head><style>.protected {background-color:#eee}</style></head>
            <body><table><tr><td id="cta" class="protected"> <!-- padding --> <a href="#help">Help</a></td>
            <td id="mixed" bgcolor="white">More <a href="#news">News</a></td>
            <td id="brand" style="background-color:#663300"><a href="#offer">Offer</a></td>
            <td id="image" style="background-color:#eee;background-image:linear-gradient(white,black)">
            <a href="#image">Picture</a></td></tr></table></body></html>"""
        fun project(dark: Boolean, original: Boolean) = Jsoup.parse(AuthoredNewsletterTheme.project(
            html, dark, 0xff141218.toInt(), -1, -1, 0xffd0bcff.toInt(), original,
        ))
        val marker = "[data-email-reader-button-paper]"
        val dark = project(true, false)
        assertEquals(listOf("cta"), dark.select(marker).eachAttr("id"))
        assertTrue(dark.select("style").any { it.data().contains("$marker)") })
        assertEquals(listOf("#help", "#news", "#offer", "#image"), dark.select("a").eachAttr("href"))
        assertTrue(project(true, true).select(marker).isEmpty())
        assertTrue(project(false, false).select(marker).isEmpty())
    }
}
