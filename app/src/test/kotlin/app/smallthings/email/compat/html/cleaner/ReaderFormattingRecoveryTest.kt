package app.smallthings.email.compat.html.cleaner

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Test

class ReaderFormattingRecoveryTest {
    @Test
    fun rejectedFormattingDiscardsPartialAnnotationsAndPreservesTheSafelistedMessage() {
        val source = """<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
            <html lang="ar"><head><style>.card { color: navy }</style><script>unsafeHead()</script></head>
            <body dir="rtl" onclick="unsafe()"><p class="card">First marker</p><script>unsafeBody()</script>
            <img src="cid:swatch" alt="Swatch"><p>Final marker</p></body></html>"""
        val failures: List<(Document) -> Unit> = listOf(
            { Regex("[") },
            { it.select("[") },
        )

        for (fail in failures) {
            val sender = Jsoup.parse(source)
            val doctype = sender.documentType()!!.outerHtml()
            val cleaned = BodyCleaner().cleanWithReaderFormatting(sender, hasStylesheets = true) { partiallyMarked ->
                partiallyMarked.body().attr("data-email-reader-prose", "partial")
                partiallyMarked.selectFirst("p")!!.remove()
                fail(partiallyMarked)
            }
            HeadCleaner().clean(sender, cleaned)

            assertThat(cleaned.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(sender.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(cleaned.body().attr("dir")).isEqualTo("rtl")
            assertThat(cleaned.select("p").map { it.text() }).isEqualTo(listOf("First marker", "Final marker"))
            assertThat(cleaned.select("script, [onclick], [data-email-reader-prose]").size).isEqualTo(0)
            assertThat(cleaned.selectFirst("style")!!.data()).isEqualTo(".card { color: navy }")
            assertThat(cleaned.selectFirst("img")!!.attr("src")).isEqualTo("cid:swatch")
        }
    }

    @Test
    fun unrelatedFormattingBugsPropagate() {
        assertFailure {
            BodyCleaner().cleanWithReaderFormatting(Jsoup.parse("<p>Mail</p>"), hasStylesheets = false) {
                throw IllegalStateException("Unexpected implementation error")
            }
        }.isInstanceOf<IllegalStateException>()
    }
}
