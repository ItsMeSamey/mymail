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
            assertEquals(
                listOf(cells[0].selectFirst("p")),
                result.select("[data-email-reader-prose]"),
            )
        }
    }

    @Test
    fun insetsOnlyTheUnpaddedParagraphOfAFullWidthNewsletter() {
        for (direction in listOf("ltr", "rtl")) {
            val original = source(first + second, scheme = "").replace("<body>", "<body dir='$direction'>")
            val result = clean(original)
            val paragraph = result.selectFirst("td.note > p")!!
            assertEquals(listOf(paragraph), result.select("[data-email-reader-prose]"))
            assertEquals("Heading", paragraph.text())
            assertEquals(direction, result.body().attr("dir"))
            assertEquals("100%", result.selectFirst("table")!!.attr("width"))
            assertEquals(first + second, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("td.bottom img")!!.attr("src"))
            assertTrue(result.select(selector).isEmpty())
            val ordinary = Jsoup.parse(HtmlProcessor(emptySet(), object : HtmlHeadProvider {
                override val headHtml = ""
            }).processForDisplay(original))
            assertTrue(ordinary.select("[data-email-reader-prose]").isEmpty())
        }
    }

    @Test
    fun paintOnlyDarkOverrideKeepsSenderColorsAndOneLogicalGutter() {
        val sheets = first + second + media
        for (scheme in listOf("", meta)) {
            val result = clean(source(sheets, scheme = scheme).replace("<body>", "<body dir='rtl'>"))
            val note = result.selectFirst("td.note")!!
            assertEquals(listOf(note.selectFirst("p")), result.select("[data-email-reader-prose]"))
            assertFalse(note.hasAttr("data-email-reader-neutral"))
            assertEquals(sheets, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("td.bottom img")!!.attr("src"))
            assertEquals(if (scheme.isEmpty()) "" else "white-matte",
                result.selectFirst("td.bottom img")!!.attr("data-email-reader-neutral"))
        }
    }

    @Test
    fun explicitZeroHorizontalPaddingStillGetsOneLogicalGutter() {
        fun checkGutter(css: String, headingHasDarkOverride: Boolean) {
            val result = clean(source(css).replace("<body>", "<body dir='rtl'>"))
            val note = result.selectFirst("td.note")!!
            val swatch = result.selectFirst("td.bottom img")!!
            assertEquals(css, listOf(note.selectFirst("p")), result.select("[data-email-reader-prose]"))
            assertEquals(if (headingHasDarkOverride) "" else "paper", note.attr("data-email-reader-neutral"))
            assertEquals(css, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", swatch.attr("src"))
            assertEquals("white-matte", swatch.attr("data-email-reader-neutral"))
        }

        for (padding in listOf("0", "0px", "8px 0", "8px 0 6px", "8px 00px 6px 0px")) {
            val reset = first.replace("color:#222", "padding:$padding;color:#222")
            checkGutter(reset + second, headingHasDarkOverride = false)
            val darkReset = media.replace("color:#eee", "color:#eee;padding:$padding")
            checkGutter(reset + second + darkReset, headingHasDarkOverride = true)
        }
    }

    @Test
    fun keepsAuthorSpacingMixedArtworkAndAmbiguousTableGrids() {
        fun unchanged(body: String = table, css: String = first + second) {
            assertTrue(body, clean(source(css, body, scheme = "")).select("[data-email-reader-prose]").isEmpty())
        }
        unchanged(css = first.replace("color:#222", "padding:0 12px;color:#222") + second)
        unchanged(css = first.replace("color:#222", "padding:8px 0 6px 2px;color:#222") + second)
        unchanged(css = first.replace("color:#222", "padding:2px;padding:0;color:#222") + second)
        unchanged(css = first + second + media.replace("color:#eee", "color:#eee;padding:0 9px"))
        unchanged(css = first + second + media.replace(".note {", ".note {padding:9px} .note {"))
        unchanged(css = first.replace("color:#222", "padding:12px;color:#222") + second + media)
        unchanged(css = first + second + "@media (max-width:320px){.note{color:#eee}}")
        unchanged(table.replace("Heading", "$img Heading"), first + second + media)
        unchanged(table.replace("cellpadding='0'", "cellpadding='12'"))
        unchanged(table.replace("width='100%'", "width='300'"))
        unchanged(table.replace("<p>Heading", "<p style='margin-inline:8px'>Heading"))
        unchanged(table.replace("<p>Heading", "Lead <p>Heading"))
        unchanged(table.replace("Heading</p>", "Heading $img</p>"))
        unchanged(table.replace("<td class='bottom'>", "<td>Other</td><td class='bottom'>"))
        unchanged(table.replace("<td class='bottom'>", "<td rowspan='2' class='bottom'>"))
        unchanged(table.replace("<td class='note'>", "<td colspan='2' class='note'>"))
        unchanged(table.replace(img, img.replace("width='32'", "width='800'")))
        unchanged(table.replace(img, img.replace("width='32'", "")))
        unchanged(table.replace(img, "<table><tr><td>Nested artwork</td></tr></table>"))
        unchanged("<div style='padding:12px'>$table</div>")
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
