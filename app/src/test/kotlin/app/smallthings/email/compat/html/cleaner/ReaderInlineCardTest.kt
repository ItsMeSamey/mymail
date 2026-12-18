package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderInlineCardTest {
    private val display = object : HtmlHeadPrefixProvider {
        override val headHtml = "<meta name='viewport' content='width=device-width'>"
        override val headPrefixHtml = "<!-- reader -->"
    }
    private val meta = "<meta name='color-scheme' content='light dark'>"
    private val border = ".sender-card { border: 1px solid #a8a8a8; }"
    private val responsive = "@media screen and (max-width:480px) { .sender-card p { margin-block:10px } }"
    private val labelColor = "@media (prefers-color-scheme:dark) { .sender-label { color:#9977dd; } }"
    private val cardPaint = "background-color:#ffffff;color:#222222;padding:6px 18px 8px 11px"
    private val swatch = "cid:paired-swatch@example.invalid"
    private val label = "<div class='sender-label'>Delivery summary</div>"
    private val table = """
        <table width='90%' align='center' cellpadding='0' cellspacing='0'>
        <tr><td class='sender-card' style='$cardPaint'>
        <p>Your delivery is ready.</p><p>Open the details from the original notification.</p></td></tr>
        <tr><td align='center'><img src='$swatch' width='32' height='16' alt='Synthetic swatch'></td></tr>
        </table>
    """.trimIndent()
    private val paper = "data-email-reader-neutral"
    private val gutter = "data-email-reader-prose"

    private fun source(
        firstSheet: String = border + labelColor,
        secondSheet: String = responsive,
        message: String = label + table,
        scheme: String = meta,
        root: String = "<html>",
    ) = "<!doctype html>$root<head>$scheme<style>$firstSheet</style><style>$secondSheet</style></head>" +
        "<body>$message</body></html>"

    private fun clean(source: String, bodyClasses: Set<String> = setOf("app-root")): Document =
        Jsoup.parse(HtmlProcessor(bodyClasses, display).processForDisplay(source))

    @Test
    fun adaptOnlyTheTextCardAndInsetItsSeparateLabel() {
        val original = source().replace("<body>", "<body dir='rtl'>")
        val document = clean(original)
        val card = document.selectFirst("td.sender-card")!!
        val label = document.selectFirst(".sender-label")!!
        assertEquals(listOf(card), document.select("[$paper]"))
        assertEquals("paper", card.attr(paper))
        assertEquals(listOf(label), document.select("[$gutter]"))
        assertEquals("rtl", document.body().attr("dir"))
        assertEquals(cardPaint, card.attr("style"))
        assertEquals(listOf(border + labelColor, responsive), document.select("style").map { it.data() })
        assertEquals("90%", document.selectFirst("table")!!.attr("width"))
        assertEquals(swatch, document.selectFirst("img")!!.attr("src"))
    }

    @Test
    fun doNotTreatNonCssWhitespaceAsPartOfAnEligibleWhiteFill() {
        fun sample(separator: String): Document {
            val authoredStyle = cardPaint.replace(
                "background-color:#ffffff",
                "background-color:#851c42;background-color:${separator}#fff",
            )
            return clean(source(message = label + table.replace(cardPaint, authoredStyle)))
        }

        for (separator in listOf("&nbsp;", "&#x2003;", "&#xB;")) {
            val document = sample(separator)
            val card = document.selectFirst("td.sender-card")!!
            assertFalse(separator, card.hasAttr(paper))
            assertTrue(card.attr("style").startsWith("background-color:#851c42;"))
            assertEquals(listOf(document.selectFirst(".sender-label")), document.select("[${gutter}]"))
        }
        val tab = sample("&#x9;").selectFirst("td.sender-card")!!
        assertEquals("paper", tab.attr(paper))
        assertTrue(tab.attr("style").contains("background-color:\t#fff"))
    }

    @Test
    fun requiresTheStandardDoctypeForClassOwnership() {
        val relevantPaint = labelColor.replace(".sender-label", ".accent").replace("#9977dd", "#222")
        val caseVariants = label.replace("sender-label", "sender-label SENDER-CARD") +
            table.replace("<p>", "<p class='ACCENT'>")
        val html5 = source(firstSheet = border + labelColor + relevantPaint, message = caseVariants)
        val legacyDoctype = """<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN">"""
        val legacy = clean(html5.replace("<!doctype html>", legacyDoctype))
        assertTrue(legacy.select("[$paper], [$gutter]").isEmpty())
        assertEquals("-//W3C//DTD HTML 4.01 Transitional//EN", legacy.documentType()!!.publicId())
        assertEquals(listOf(border + labelColor + relevantPaint, responsive), legacy.select("style").map { it.data() })

        val standard = clean(html5)
        assertEquals(listOf(standard.selectFirst("td.sender-card")), standard.select("[$paper]"))
        assertEquals(listOf(standard.selectFirst(".sender-label")), standard.select("[$gutter]"))
    }

    @Test
    fun overlappingDarkPaintStaysWithItsAuthor() {
        val senderPaint = labelColor.replace(".sender-label", ".paint-owner")
            .replace("color:#9977dd", "background-color:#24364b !important; color:#f4f4f4 !important")
        val ancestorClass = table.replace("<table ", "<table class='paint-owner' ")
        val descendantClass = table.replace("<p>", "<p class='paint-owner'>")
        val cases = listOf(
            clean(source(firstSheet = border + senderPaint.replace(".paint-owner", ".sender-card"))),
            clean(source(firstSheet = border + senderPaint, message = label + ancestorClass)),
            clean(source(firstSheet = border + senderPaint, message = label + descendantClass)),
            clean(source(firstSheet = border + senderPaint, root = "<html class='paint-owner'>")),
            clean(source(firstSheet = border + senderPaint), bodyClasses = setOf("paint-owner")),
        )
        for (document in cases) {
            assertTrue(document.select("[$paper]").isEmpty())
            assertEquals(listOf(document.selectFirst(".sender-label")), document.select("[$gutter]"))
            assertTrue(document.selectFirst("style")!!.data().contains("#24364b !important"))
        }
    }

    @Test
    fun preserveAuthorLayoutAndUnknownStyles() {
        val paddedLabel = source(message = label.replace("<div ", "<div style='padding-inline:5px 11px' ") + table)
        val unknown = listOf(
            source(firstSheet = border + labelColor.replace(".sender-label", ".sender-label:hover")),
            source(firstSheet = border + labelColor.replace(".sender-label", ".sender-label, .sender-card")),
            source(firstSheet = border + labelColor.replace("#9977dd", "var(--sender-ink)")),
            source(firstSheet = border + labelColor + "@keyframes card { from { opacity:0 } }"),
            source(firstSheet = "@import 'author-layout.css';" + border + labelColor),
            source(firstSheet = border + labelColor, secondSheet = responsive.replace("margin-block", "margin-inline")),
            source(firstSheet = border + labelColor, secondSheet = responsive.replace("10px", "-10px")),
            source(firstSheet = border.replace("#a8a8a8", "currentColor") + labelColor),
            paddedLabel,
            source(message = label + table.replace("<p>", "<p style='writing-mode:vertical-rl'>")),
            source(root = "<html style='writing-mode:vertical-rl'>"),
        )
        for (original in unknown) {
            assertTrue(original, clean(original).select("[$paper], [$gutter]").isEmpty())
        }
        val padded = clean(paddedLabel).selectFirst(".sender-label")!!
        assertEquals("padding-inline:5px 11px", padded.attr("style"))
    }

    @Test
    fun preserveTheArtworkOnlyAndNoSchemeControls() {
        val artwork = table.replace(
            "<p>Your delivery is ready.</p><p>Open the details from the original notification.</p>",
            "<img src='$swatch' alt='Synthetic swatch'>",
        )
        val imageCard = clean(source(message = label + artwork))
        assertTrue(imageCard.select("[$paper]").isEmpty())
        assertEquals(2, imageCard.select("img[src='$swatch']").size)
        val none = clean(source(scheme = ""))
        assertFalse(none.selectFirst("td.sender-card")!!.hasAttr(paper))
        assertTrue(none.selectFirst(".sender-label")!!.hasAttr(gutter))
    }
}
