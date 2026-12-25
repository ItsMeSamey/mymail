package app.smallthings.email.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.jsoup.Jsoup
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderCssPlatformTest {
    @Test
    fun authoredCardAndResponsiveLayoutUseThePlatformRegexEngine() {
        val processor = HtmlProcessor(emptySet(), object : HtmlHeadPrefixProvider {
            override val headHtml = "<meta name='viewport' content='width=device-width'>"
            override val headPrefixHtml = "<!-- reader -->"
        })
        val css = """.sender-card { border: 1px solid #a8a8a8; }
            @media screen and (max-width:480px) { .sender-card p { margin-block:10px } }
            @media (prefers-color-scheme:dark) { .unrelated { color:#555555; } }"""
        val html = """<!doctype html><html><head><meta name="color-scheme" content="light dark">
            <style>$css</style></head><body><div>Delivery notice</div><table width="90%"><tr>
            <td class="sender-card" style="background-color:#fff;color:#222;padding:6px 18px"><p>Footer details</p></td>
            </tr><tr><td><img src="cid:swatch" alt="Four color swatch"></td></tr></table></body></html>"""

        repeat(2) {
            val doc = Jsoup.parse(processor.processForDisplay(html))
            assertThat(doc.selectFirst("div")!!.text()).isEqualTo("Delivery notice")
            assertThat(doc.selectFirst("td.sender-card")!!.text()).isEqualTo("Footer details")
            assertThat(doc.selectFirst("img")!!.attr("src")).isEqualTo("cid:swatch")
            assertThat(doc.selectFirst("div")!!.hasAttr("data-email-reader-prose")).isEqualTo(true)
            assertThat(doc.selectFirst("td.sender-card")!!.attr("data-email-reader-neutral")).isEqualTo("paper")
        }
    }
}
