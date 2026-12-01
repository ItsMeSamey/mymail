package app.smallthings.email.legacy.view

import androidx.core.graphics.ColorUtils
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.smallthingz.blitz.ReaderTextContrast
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeColorScheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class ReaderEffectiveColorsTest {
    private val source = """<html><head><style>:root{--copy:#181818}.caption{color:rgba(0,0,0,.58)}.copy{color:var(--copy)}</style></head>
        <body><div id="night" style="background-color:#121212">
        <p id="important" style="color:black!important">Briefing</p><font id="legacy" color="#333">Notes</font>
        <p id="positive" style="color:#dedede">Readable</p></div>
        <table id="sheet" bgcolor="#fff"><tr><td><p id="muted" class="caption">Secondary</p>
        <p id="var" class="copy">Headlines</p></td></tr></table></body></html>"""
    private fun projection(dark: Boolean, original: Boolean = false) =
        NativeReaderProjection(source, NativeColorScheme.fallback(dark), dark, "--quote", original)

    private fun lastColor(element: Element, prop: String): Int {
        val value = element.attr("style").split(';').last { it.substringBefore(':').trim() == prop }
            .substringAfter(':').substringBefore('!').trim().removePrefix("#")
        return Integer.rotateRight(value.toLong(16).toInt(), 8)
    }

    @Test
    fun authoredInkIncludingInheritedVariablesAlphaAndImportantMeetsContrastOnItsOwnBacking() {
        val projected = Jsoup.parse(projection(true).layoutSource())
        for (id in listOf("important", "legacy")) {
            val ink = lastColor(projected.getElementById(id)!!, "color")
            assertThat(ColorUtils.calculateContrast(ink, 0xff121212.toInt()) >= 4.5).isTrue()
        }
        val paper = lastColor(projected.getElementById("sheet")!!, "background-color")
        for (id in listOf("muted", "var")) {
            assertThat(ColorUtils.calculateContrast(lastColor(projected.getElementById(id)!!, "color"), paper) >= 4.5).isTrue()
        }
        assertThat(projected.getElementById("positive")!!.attr("style").contains("#dedede")).isTrue()
    }

    @Test
    fun lowAlphaInkClearsTheFloorUnderAndroidCompositingAndBlankImagesDoNotBecomeWhitePaper() {
        val backdrop = 0xff303030.toInt()
        val repaired = ReaderTextContrast.foreground(0x20999999, backdrop)
        assertThat(ColorUtils.calculateContrast(repaired, backdrop) >= 4.5).isTrue()
        assertThat(ReaderTextContrast.foreground(0x00999999, backdrop)).isEqualTo(0x00999999)
        val paper = "<html><head></head><body style='background:white'><p>Content</p>" +
            "<img id='hero' width='300' height='100' src='https://example.org/image' alt='Offer'>" +
            "<img id='logo' src='cid:logo' width='40' height='20' alt='Logo'></body></html>"
        val result = NativeReaderProjection(paper, NativeColorScheme.fallback(true), true, "--quote").layoutSource()
        val doc = Jsoup.parse(result)
        assertThat(result.contains("--mail-matte")).isFalse()
        assertThat(doc.getElementById("hero")!!.attr("style").contains("background")).isFalse()
        assertThat(lastColor(doc.getElementById("logo")!!, "background-color")).isEqualTo(0xffffffff.toInt())
    }

    @Test
    fun hiddenPreheaderKeepsLayoutAndDropsOutOfTheReadableCopy() {
        val head = "<head><style>.preview{opacity:0}.reveal{opacity:1!important}.skip{display:none}</style></head>"
        val html = "<html>" + head + "<body><p>First</p><div id='hidden' class='preview'><span>Preheader</span></div><p>Last</p></body></html>"
        for (original in listOf(true, false)) {
            val rendered = Jsoup.parse(NativeReaderProjection(html, NativeColorScheme.fallback(true), true, "--quote", original).layoutSource())
            assertThat(rendered.body().hasAttr("data-email-reader-invisible-layout")).isTrue()
            assertThat(rendered.getElementById("hidden")!!.attr("aria-hidden")).isEqualTo("true")
            assertThat(rendered.getElementById("hidden")!!.hasAttr("inert")).isTrue()
            assertThat(rendered.getElementById("hidden")!!.text()).isEqualTo("Preheader")
        }
        val readable = Jsoup.parse(html)
        AuthoredTextContrast.removeInvisibleContent(readable)
        assertThat(readable.body().text()).isEqualTo("First Last")
        for (other in listOf(
            "<div class='preview reveal'>Visible</div>", "<div class='preview skip'>Hidden</div>",
            "<div class='preview'></div><p>Visible</p>", "<p style='opacity:.5'>Visible</p>",
        )) {
            val doc = Jsoup.parse(NativeReaderProjection("<html>" + head + "<body>" + other + "</body></html>",
                NativeColorScheme.fallback(true), true, "--quote").layoutSource())
            assertThat(doc.body().hasAttr("data-email-reader-invisible-layout")).isFalse()
        }
    }

    @Test
    fun transparentReachUsesSelectedCanvasInkWhileOpaqueAndOriginalKeepTheirOwnPaint() {
        for (paper in listOf("", " style='background:transparent'")) {
            val html = "<html><head></head><body" + paper + "><table><tr><td style='color:black'>First</td></tr></table></body></html>"
            // Exact active dark Mail palette: a minimal repair over black does not clear the
            // browser's transparent dark canvas. Other palettes may already pass on both paints.
            val scheme = NativeColorScheme.fallback(true).copy(
                background = 0xff000000.toInt(), onSurface = 0xfffcfaff.toInt(),
                onSurfaceVariant = 0xffc9cad4.toInt(), primary = 0xffb7caff.toInt(),
            )
            val projected = NativeReaderProjection(html, scheme, true, "--quote").layoutSource()
            val rich = ExtendedMessageDocument.prepare(projected).html
            assertThat(Jsoup.parse(rich).selectFirst("td")!!.hasAttr("data-email-reader-canvas-ink")).isTrue()
            val selectedInk = lastColor(Jsoup.parse(rich).selectFirst("td")!!, "color")
            assertThat(ColorUtils.calculateContrast(selectedInk, 0xff121212.toInt()) >= 4.5).isTrue()
            assertThat(lastColor(Jsoup.parse(projected).selectFirst("td")!!, "color") == selectedInk).isFalse()
            val original = NativeReaderProjection(html, scheme, true, "--quote", true).layoutSource()
            assertThat(ExtendedMessageDocument.prepare(original).html.contains("data-email-reader-canvas-ink")).isFalse()
            val opaque = html.replace("<table>", "<table style='background:#121212'>")
            assertThat(NativeReaderProjection(opaque, scheme, true, "--quote").layoutSource().contains("data-email-reader-canvas-ink")).isFalse()
        }
    }

    @Test
    fun forcedLightNeutralizesDarkPaperAndOriginalRestoresSenderStylesAcrossAlternatingBinds() {
        val light = Jsoup.parse(projection(false).layoutSource())
        assertThat(lastColor(light.getElementById("night")!!, "background-color")).isEqualTo(NativeColorScheme.fallback(false).background)
        val original = projection(true, true)
        val html = original.layoutSource()
        assertThat(original.layoutSource() === html).isTrue()
        assertThat(html.contains("mail-reader-surface:")).isFalse()
        val originalDoc = Jsoup.parse(html)
        assertThat(originalDoc.getElementById("night")!!.attr("style")).isEqualTo("background-color:#121212")
        assertThat(originalDoc.getElementById("important")!!.attr("style")).isEqualTo("color:black!important")
        assertThat(originalDoc.getElementById("sheet")!!.attr("bgcolor")).isEqualTo("#fff")
        assertThat(projection(true).layoutSource().contains("mail-reader-surface:")).isTrue()
    }
}
