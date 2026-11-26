package app.smallthings.email.compat.html.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlHeadPrefixProviderTest {
    private val prefix = "<!--trusted-prefix--><!--trusted-end-->"
    private val appHead = "<style>.app { margin: 0; }</style>"
    private val base = object : HtmlHeadProvider { override val headHtml = appHead }
    private val withPrefix = object : HtmlHeadPrefixProvider {
        override val headHtml = appHead
        override val headPrefixHtml = prefix
    }

    @Test
    fun `prefix is before authored styles without changing any other sanitized output`() {
        val source = """
            <html><head><style>* { color: red; }</style></head>
            <body style="background: blue" text="green" link="orange" vlink="purple" alink="pink">
            <font color="yellow">Author</font><a href="https://example.test/">link</a></body></html>
        """.trimIndent()
        val expected = HtmlProcessor(setOf("app-root"), base).processForDisplay(source)
        val actual = HtmlProcessor(setOf("app-root"), withPrefix).processGeneratedContentForDisplay(source)
        assertEquals(expected, actual.replace(prefix, ""))
        assertTrue(actual.startsWith("<html><head>$prefix<style>"))
        assertTrue(actual.indexOf("* { color: red; }") < actual.indexOf(".app { margin: 0; }"))
    }

    @Test
    fun `prefix is inserted after sanitizer rejects active markup and sender head comments`() {
        val source = "<html><head>$prefix<script>alert(1)</script>" +
            "<meta http-equiv=\"refresh\" content=\"0;url=https://example.test\"></head>" +
            "<body onload=\"alert(2)\"><img src=\"cid:part1\" onerror=\"alert(3)\">body</body></html>"
        val actual = HtmlProcessor(emptySet(), withPrefix).processGeneratedContentForDisplay(source)
        assertEquals(1, Regex(Regex.escape(prefix)).findAll(actual).count())
        assertFalse(actual.contains("<script"))
        assertFalse(actual.contains("http-equiv"))
        assertFalse(actual.contains("onload"))
        assertFalse(actual.contains("onerror"))
        assertTrue(actual.contains("src=\"cid:part1\""))
    }
    @Test
    fun `only unframed prose receives a reader gutter marker`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        val prose = "<div dir=rtl><p style='text-align:right'>Hello <a href='https://example.test'>link</a></p></div>"
        fun body(html: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(html)).body()
        val marker = "data-email-reader-prose"
        assertTrue(body(prose).hasAttr(marker))
        assertFalse(org.jsoup.Jsoup.parse(processor.processGeneratedContentForDisplay(prose)).body().hasAttr(marker))
        for (source in listOf(
            "<style>@media(max-width:480px){p{padding:4px}}</style>$prose",
            "<div style='padding-inline:20px'>$prose</div>",
            "<a href='https://example.test'><span style='margin:1em'>link</span></a>",
            "<body $marker><table width=100% cellpadding=12><tr><td>$prose</td></tr></table></body>",
            "<div><img src='cid:logo'>$prose</div>",
        )) {
            assertFalse(body(source).hasAttr(marker))
        }
        val withMargin = body("<body marginwidth=24>$prose</body>")
        assertEquals("24", withMargin.attr("marginwidth"))
        assertFalse(withMargin.hasAttr(marker))
    }

    @Test
    fun `ordinary sender HTML path never opts in through a prefix-capable provider`() {
        val source = "<html><head><style>body {background: white}</style></head>" +
            "<body><div style=\"background: white\">No authored foreground</div></body></html>"
        val expected = HtmlProcessor(emptySet(), base).processForDisplay(source)
        val actual = HtmlProcessor(emptySet(), withPrefix).processForDisplay(source)
        assertEquals(expected, actual)
        assertFalse(actual.contains(prefix))
    }

}
