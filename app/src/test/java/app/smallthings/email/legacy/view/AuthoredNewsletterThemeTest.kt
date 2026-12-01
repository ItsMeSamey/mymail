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
