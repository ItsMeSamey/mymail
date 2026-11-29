package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderClassPaperTest {
    private val provider = object : HtmlHeadPrefixProvider {
        override val headHtml = ""
        override val headPrefixHtml = "<!-- reader -->"
    }
    private val processor = HtmlProcessor(emptySet(), provider)
    private val first = ".note {color:#222;background:#fff}"
    private val second = ".bottom {background-color:white;color:#555;padding:12px}"
    private val media = "@media (prefers-color-scheme: dark) { .note {background-color:#202124;color:#eee} }"
    private val meta = "<meta name='color-scheme' content='light dark'>"
    private val img = "<img src='cid:swatch@example.invalid' width='32' height='16' alt='Logo'>"
    private val table = "<table width='100%' cellpadding='0' cellspacing='0'><tr><td class='note'><p>Heading</p></td></tr>" +
        "<tr><td class='bottom'>$img Footer details</td></tr></table>"
    private val selector = "[data-email-reader-neutral]"

    private fun source(css: String, body: String = table, scheme: String = meta) =
        "<!doctype html><html><head>$scheme<style>$css</style></head><body>$body</body></html>"

    private fun clean(source: String) = Jsoup.parse(processor.processForDisplay(source))

    @Test
    fun respectsAuthorCascadeLayoutAndImageBacking() {
        for (suffix in listOf("", media)) {
            val original = source(first + second + suffix)
            val result = clean(original)
            val cells = result.select("td")
            assertEquals(if (suffix.isEmpty()) "paper" else "", cells[0].attr("data-email-reader-neutral"))
            assertEquals("paper", cells[1].attr("data-email-reader-neutral"))
            assertEquals("white-matte", result.selectFirst("img")!!.attr("data-email-reader-neutral"))
            assertEquals(first + second + suffix, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("img")!!.attr("src"))
            assertFalse(result.body().hasAttr("style"))
            assertTrue(result.select("[data-email-reader-prose]").isEmpty())
        }
    }

    @Test
    fun declinesUnprovenOrAuthoredPaintAndImageOnlyCells() {
        fun neither(source: String) = assertTrue(source, clean(source).select(selector).isEmpty())
        neither(source(first + second, scheme = ""))
        for (extra in listOf(".bottom:hover{color:red}", "strong{color:#f00}", "/* open", media.dropLast(1),
            ".note{color:#000}", "@media screen{.note{color:#222}}", ".x{background:url(art)}",
            ".x{position:absolute}", " ".repeat(2049))) {
            neither(source(first + second + extra))
        }
        val branded = source(first.replace("#fff", "#2476aa") + second, table.replace(" Footer details", ""))
        neither(branded)
        val wrapped = source(first + second, "<div style='background:#236'>$table</div>")
        neither(wrapped)
        val mixed = clean(source(first + second, table.replace(img, "<a href='https://example.invalid'>$img</a>")))
        assertFalse(mixed.select("td")[1].hasAttr("data-email-reader-neutral"))
        for (unsupported in listOf("$img$img", img.replace("cid:swatch@example.invalid", "cid:"),
            img.replace(" alt=", " style='background:black' alt="))) {
            assertFalse(clean(source(first + second, table.replace(img, unsupported))).select("td")[1]
                .hasAttr("data-email-reader-neutral"))
        }
        assertFalse(clean(source(first + second, table.replace("Footer details", "\u200b"))).select("td")[1]
            .hasAttr("data-email-reader-neutral"))
        val external = clean(source(first + second, table.replace("cid:swatch@example.invalid", "https://example.invalid/img")))
        assertFalse(external.select("td")[1].hasAttr("data-email-reader-neutral"))
    }
}
