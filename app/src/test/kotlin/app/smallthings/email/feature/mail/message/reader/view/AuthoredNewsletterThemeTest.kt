package app.smallthings.email.legacy.view

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.jsoup.Jsoup
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeColorScheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class AuthoredNewsletterThemeTest {
    private fun project(body: String, dark: Boolean, css: String = "") = Jsoup.parse(
        NativeReaderProjection(
            "<html><head><style>$css</style></head><body>$body</body></html>",
            NativeColorScheme.fallback(dark), dark, "--quote",
        ).layoutSource(),
    )

    @Test
    fun onlyFullWidthWhiteNewsletterPaperSharesThePageBacking() {
        val table = """<table class="edition" bgcolor="white"><tr><td style="padding:16px">
            <table class="inside" bgcolor="#fff"><tr><td>Bulletin</td></tr>
            <tr><td bgcolor="navy"><table width="100%" bgcolor="white"><tr><td>Card</td></tr></table></td></tr>
            </table></td></tr></table>"""
        val css = ".edition,.inside{width:100%;background-color:white}"
        val clear = "background-color:transparent!important"
        for (dark in listOf(false, true)) {
            val doc = project(table, dark, css)
            assertThat(doc.select("table").map { clear in it.attr("style") } == listOf(true, true, false)).isTrue()
            for (protected in listOf(".edition{width:80%}", ".edition{max-width:512px}",
                "body{background:navy}", "body{background-image:linear-gradient(white,navy)}",
                ".edition{background-image:url(cid:wall)}", "@media(max-width:480px){.edition{width:50%}}")) {
                assertThat(project(table, dark, css + protected).select("table").none { clear in it.attr("style") }).isTrue()
            }
            val original = AuthoredNewsletterTheme.project("<html><head><style>$css</style></head><body>$table</body></html>",
                dark, -0x1000000, -1, -1, -1, true)
            assertThat(original.contains(clear)).isFalse()
        }
    }

    @Test
    fun responsiveTypePreservesThePageBackingAndTheAuthoredCard() {
        val body = """<table width="100%" bgcolor="white"><tr><td><h2>Release is live</h2>
            <table class="details" bgcolor="white" style="max-width:320px;border:1px solid gray">
            <tr><td><a href="https://example.invalid/status">Review</a></td></tr></table></td></tr></table>"""
        val css = "@media(max-width:480px){.details{font-size:15px;line-height:1.5}a{font-weight:bold}}"
        val clear = "background-color:transparent!important"
        for (dark in listOf(false, true)) {
            val doc = project(body, dark, css)
            assertThat(doc.select("table").map { clear in it.attr("style") } == listOf(true, false)).isTrue()
            assertThat(doc.select("style").any { "font-size:15px" in it.data() }).isTrue()
            assertThat(doc.select("a").single().attr("href") == "https://example.invalid/status").isTrue()
            for (paintOrBox in listOf("background:red", "background-image:url(cid:art)", "border:1px solid", "width:90%")) {
                val guarded = project(body, dark, "@media(max-width:480px){table{font-size:15px;$paintOrBox}}")
                assertThat(guarded.selectFirst("table")!!.attr("style").contains(clear)).isFalse()
            }
            val theme = project(body, dark, "@media(prefers-color-scheme:dark){table{background:#222}}")
            assertThat(theme.selectFirst("table")!!.attr("style").contains(clear)).isFalse()
        }
    }

    @Test
    fun authoredPaperUsesTheSelectedPaletteAndKeepsImageAndNavigationIdentities() {
        val body = """<table bgcolor="#ffffff"><tr><td style="color:#333333">Offer</td></tr>
            <tr><td style="background:#142857;color:white"><a href="https://example.org/">Visit</a></td></tr>
            <tr><td><img src="cid:brand"></td></tr></table>"""
        val dark = project(body, true)
        assertThat(dark.body().hasAttr("data-email-reader-adaptive-paper")).isTrue()
        assertThat(dark.select("img").single().attr("src") == "cid:brand").isTrue()
        assertThat(dark.select("a").single().attr("href") == "https://example.org/").isTrue()
        assertThat(project(body, false).body().hasAttr("data-email-reader-adaptive-paper")).isFalse()
    }

    @Test
    fun unrelatedPrintAndHiddenPaintLeaveTheCompactRouteAvailable() {
        val gradient = "linear-gradient(to right,#09274d,#004963)"
        val card = "<div class='card'>Offer</div>"
        for (dark in listOf(false, true)) {
            for (css in listOf(
                ".card{background-image:$gradient;background-image:none}",
                ".card{background-image:$gradient}.card{background:#000}",
            )) assertThat(project(card, dark, css).body().hasAttr("data-email-reader-local-gradient")).isFalse()
            val hidden = "<div class='card'><span hidden>Print only</span></div>"
            assertThat(project(hidden, dark, ".card{background-image:$gradient}").body().hasAttr("data-email-reader-local-gradient")).isFalse()
        }
        assertThat(project(card, true, ".unused{background:white}").body().hasAttr("data-email-reader-adaptive-paper")).isFalse()
    }

    @Test
    fun onlyLocalGradientBehindVisibleContentNeedsTheRichPaintRoute() {
        val cta = "<div class='card'>View offer</div>"
        val gradient = "background-image:linear-gradient(to right,#09274d,#004963);color:white"
        for (dark in listOf(false, true)) {
            assertThat(project(cta, dark, ".card{$gradient}").body().hasAttr("data-email-reader-local-gradient")).isTrue()
            assertThat(project(cta, dark, ".unused{$gradient}").body().hasAttr("data-email-reader-local-gradient")).isFalse()
            assertThat(project("<p>linear-gradient(red,blue)</p>", dark).body().hasAttr("data-email-reader-local-gradient")).isFalse()
            assertThat(project("<div style='background-image:url(https://example.org/a.png)'>Offer</div>", dark)
                .body().hasAttr("data-email-reader-local-gradient")).isFalse()
        }
    }
}
