package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.jsoup.Jsoup
import org.junit.Test

class ReaderFormattingRecoveryTest {
    @Test
    fun rejectedSelectorsPreserveTheSafelistedMessageAcrossTheNativeBridge() {
        val source = """<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
            <html lang="ar"><head><style>.card { color: navy }</style><script>unsafeHead()</script></head>
            <body dir="rtl" onclick="unsafe()"><p class="card">First marker</p><script>unsafeBody()</script>
            <img src="cid:swatch" alt="Swatch"><p>Final marker</p></body></html>"""
        // The Rust cleaner unit suite also injects partial edits and unrelated failures.
        val policy = HtmlDisplayPolicy("", "", emptyList())
        for (selector in listOf("_bad", "-invalid")) {
            val css = ".card { color: navy } $selector { padding: 2px }"
            val input = source.replace(".card { color: navy }", css)
            val sender = Jsoup.parse(input)
            val doctype = sender.documentType()!!.outerHtml()
            val cleaned = Jsoup.parse(HtmlSanitizer.display(input, false, policy))

            assertThat(cleaned.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(sender.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(cleaned.body().attr("dir")).isEqualTo("rtl")
            assertThat(cleaned.select("p").map { it.text() }).isEqualTo(listOf("First marker", "Final marker"))
            assertThat(cleaned.select("script, [onclick], [data-email-reader-prose]").size).isEqualTo(0)
            assertThat(cleaned.selectFirst("style")!!.data()).isEqualTo(css)
            assertThat(cleaned.selectFirst("img")!!.attr("src")).isEqualTo("cid:swatch")
        }
    }
}
