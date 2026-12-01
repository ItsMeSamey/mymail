package app.smallthings.email.compat.html.cleaner

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ReaderImageSourcesTest {
    @Test
    fun rewritePreservesSenderBytesAndDecodesAttributeValues() {
        val original = "https://example.test/photo?a=1&amp;b=2"
        val source = """<table width='100%' style="padding:12px"><tr><td>
            <a href='$original'>Image</a><!-- <img src='$original'> -->
            <img title='$original' src="$original" width=180 srcset='https://example.test/other 2x'>
            <img src='$original' style='height:20px'><img src=https://example.test/missing>
            <img src='cid:attachment'></td></tr></table>"""
        val observed = mutableListOf<String>()
        val rendered = ReaderImageSources.project(source) {
            observed += it
            if (it == "https://example.test/photo?a=1&b=2") "cid:reader-local-1" else null
        }
        val expected = source.replace("src=\"$original\"", "src=\"cid:reader-local-1\"")
            .replace("<img src='$original' style=", "<img src='cid:reader-local-1' style=")
        assertEquals(expected, rendered.html)
        assertEquals(listOf("https://example.test/photo?a=1&b=2", "https://example.test/photo?a=1&b=2",
            "https://example.test/missing"), observed)
    }

    @Test
    fun sanitizerOutputPreservesImageAndTableLayoutWithMixedHits() {
        val head = object : HtmlHeadPrefixProvider {
            override val headPrefixHtml = "<!--generated-->"
            override val headHtml = "<style>p { color:inherit }</style>"
        }
        val authored = """<table width='100%'><tr><td style='padding:0 25px'>
            <img src='https://example.test/one' srcset='https://example.test/other 2x' width=180>
            <img src='https://example.test/two'></td></tr></table>"""
        val sanitized = HtmlProcessor(emptySet(), head).processForDisplay(authored)
        val rendered = ReaderImageSources.project(sanitized) { if (it.endsWith("/one")) "cid:reader-1" else null }
        assertEquals(sanitized.replace("src=\"https://example.test/one\"", "src=\"cid:reader-1\""), rendered.html)
        val body = Jsoup.parse(rendered.html).body()
        assertEquals("100%", body.selectFirst("table")!!.attr("width"))
        assertEquals("padding:0 25px", body.selectFirst("td")!!.attr("style"))
        assertEquals("180", body.selectFirst("img")!!.attr("width"))
        assertEquals(listOf("cid:reader-1", "https://example.test/two"), body.select("img").eachAttr("src"))
    }

    @Test
    fun noHitsReturnOriginalAndUnquotedSourcesKeepTheirSpacing() {
        val source = "<img  src=https://example.test/one  height=8>"
        assertSame(source, ReaderImageSources.project(source) { null }.html)
        assertEquals("<img  src=cid:reader-1  height=8>", ReaderImageSources.project(source) { "cid:reader-1" }.html)
    }
    @Test
    fun onlyCompletedKnownExternalImagesSuppressTheAction() {
        val images = "<img src='https://example.test/a'><img src='cid:attachment'><img src='data:image/png,local'>"
        fun projection(prefix: String = "", extra: String = "") =
            ReaderImageSources.project(prefix + images + extra) { if (it.endsWith("/a")) "cid:reader-a" else null }
        assertEquals(true, projection("<style>:where(p:not(.hidden)){color:var(--ink);margin:0}</style>").allExternalImagesCached)
        for (other in listOf("<img src='https://example.test/missing'>", "<img src='relative.png'>",
            "<img srcset='https://example.test/higher 2x'>", "<table background='https://example.test/back'>",
            "<div style='background:url(https://example.test/back)'>", "<style>@import 'sheet.css';</style>")) {
            assertEquals(other, false, projection(extra = other).allExternalImagesCached)
        }
    }

    @Test
    fun tableFosterParentingDoesNotMoveInputBytes() {
        val source = "<table><img src='https://example.test/a'><tr><td><img src='https://example.test/b'></td></tr></table>"
        assertEquals(source.replace("https://example.test/", "cid:reader-"),
            ReaderImageSources.project(source) { "cid:reader-" + it.last() }.html)
    }

    @Test
    fun excessImageReferencesRetainSenderSourceAndConsent() {
        fun render(count: Int, url: (Int) -> String) = ReaderImageSources.project(buildString {
            repeat(count) { append("<img src='").append(url(it)).append("'>") }
            append("<p>End of message</p>")
        }) { "cid:reader-local" }
        val distinct = render(129) { "https://example.test/$it" }
        assertEquals(false, distinct.allExternalImagesCached)
        assertEquals(128, Jsoup.parse(distinct.html).select("img[src=cid:reader-local]").size)
        assertEquals(true, distinct.html.endsWith("<img src='https://example.test/128'><p>End of message</p>"))

        val repeated = render(1025) { "https://example.test/same" }
        assertEquals(false, repeated.allExternalImagesCached)
        assertEquals(1024, Jsoup.parse(repeated.html).select("img[src=cid:reader-local]").size)
        assertEquals(true, repeated.html.endsWith("<img src='https://example.test/same'><p>End of message</p>"))
    }

    @Test
    fun shippingSanitizerRetainsCssBackgroundsAndSvgImageUrlsAndDropsSrcsetAndInlineSvg() {
        val head = object : HtmlHeadPrefixProvider {
            override val headPrefixHtml = "<!--generated-->"
            override val headHtml = ""
        }
        val source = """<head><style>.masthead{background-image:url(https://example.test/head.png)}</style></head>
            <body><table background="https://example.test/table.png"><tr><td class="masthead"
            style="background-image:url(https://example.test/cell.png)">
            <img src="https://example.test/photo.png" srcset="https://example.test/photo2.png 2x">
            <img src="https://example.test/vector.svg"><img src="http://example.test/clear.png">
            <svg><image href="https://example.test/vector-photo.png"></image></svg></td></tr></table></body>"""
        val sanitized = HtmlProcessor(emptySet(), head).processForDisplay(source)
        val doc = Jsoup.parse(sanitized)
        assertEquals(".masthead{background-image:url(https://example.test/head.png)}", doc.selectFirst("style")!!.data())
        assertEquals("https://example.test/table.png", doc.selectFirst("table")!!.attr("background"))
        assertEquals("background-image:url(https://example.test/cell.png)", doc.selectFirst("td")!!.attr("style"))
        assertEquals(listOf("https://example.test/photo.png", "https://example.test/vector.svg", "http://example.test/clear.png"),
            doc.select("img").eachAttr("src"))
        assertEquals(0, doc.select("[srcset], svg, image").size)
        val result = ReaderImageSources.project(sanitized) { if (it.endsWith("/photo.png")) "cid:reader-photo" else null }
        assertEquals(false, result.allExternalImagesCached)
        assertEquals(sanitized.replace("src=\"https://example.test/photo.png\"", "src=\"cid:reader-photo\""), result.html)
    }

}
