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
            .substringAfter(':').substringBefore('!').trim()
        if (!value.startsWith('#')) return android.graphics.Color.parseColor(value)
        return Integer.rotateRight(value.drop(1).toLong(16).toInt(), 8)
    }

    @Test
    fun gradientContrastProofCoversEveryStopAndKeepsRoutingIndependent() {
        val conflict = "linear-gradient(to right,#fff 0%,maroon 5%,maroon 95%,#fff 100%)"
        val unknown = "linear-gradient(to right,#fff,var(--accent),#fff)"
        val long = "linear-gradient(" + List(16) { "#fff" }.plus("maroon").joinToString(",") + ")"
        val safe = "linear-gradient(to right,#09274d 0%,rgb(0,73,99) 100%)"
        val crossing = "linear-gradient(#ff0000,#00a800)"
        val black = 0xff000000.toInt()
        for (endpoint in listOf(0xffff0000.toInt(), 0xff00a800.toInt())) {
            assertThat(ReaderTextContrast.foreground(black, endpoint)).isEqualTo(black)
        }
        assertThat(ColorUtils.calculateContrast(black, 0xff805400.toInt()) < 4.5).isTrue()

        val translucentInk = 0x7fd8f7e7
        val second = 0xff270039.toInt()
        assertThat(ReaderTextContrast.foreground(translucentInk, 0xff271239.toInt())).isEqualTo(translucentInk)
        assertThat(ColorUtils.calculateContrast(ReaderTextContrast.over(translucentInk, second), second) < 4.5).isTrue()
        val alphaGradient = "linear-gradient(#271239,#270039)"
        fun projected(image: String, dark: Boolean, original: Boolean, color: String, childStyle: String = ""): org.jsoup.nodes.Document {
            val html = "<html><head></head><body><div style='--accent:maroon;background-image:$image'>" +
                "<a id='link' href='#receipt' style='color:$color;$childStyle'>Monthly total</a></div></body></html>"
            return Jsoup.parse(NativeReaderProjection(html, NativeColorScheme.fallback(dark), dark, "--quote", original).layoutSource())
        }
        for (dark in listOf(false, true)) {
            for (image in listOf(conflict, unknown, long, crossing, "linear-gradient(#fff,rgba(255,255,255,.999),#fff)",
                    "linear-gradient(in oklab,#fff,#fff)", "linear-gradient(#fff,50%,#fff)",
                    "linear-gradient(#fff,#fff),linear-gradient(#fff,#fff)")) {
                val forced = projected(image, dark, false, "black")
                val link = forced.getElementById("link")!!
                assertThat(link.attr("href")).isEqualTo("#receipt")
                assertThat(link.select("span[style*=background-color]").single().text()).isEqualTo("Monthly total")
                if (image in listOf(conflict, unknown, long, crossing)) {
                    assertThat(forced.body().hasAttr("data-email-reader-local-gradient")).isTrue()
                    val original = projected(image, dark, true, "black")
                    assertThat(original.body().hasAttr("data-email-reader-local-gradient")).isTrue()
                    assertThat(original.getElementById("link")!!.childrenSize()).isEqualTo(0)
                }
            }
            val alphaDoc = projected(alphaGradient, dark, false, "#d8f7e77f")
            assertThat(alphaDoc.body().hasAttr("data-email-reader-local-gradient")).isTrue()
            val alphaLink = alphaDoc.getElementById("link")!!
            val backing = lastColor(alphaLink.select("span[style*=background-color]").single(), "background-color")
            val repaired = lastColor(alphaLink, "color")
            assertThat(backing ushr 24).isEqualTo(255)
            assertThat(ColorUtils.calculateContrast(ReaderTextContrast.over(repaired, backing), backing) >= 4.5).isTrue()
            val authored = projected(alphaGradient, dark, true, "#d8f7e77f").getElementById("link")!!
            assertThat(authored.childrenSize()).isEqualTo(0)
            assertThat(lastColor(authored, "color")).isEqualTo(translucentInk)
            val bright = projected(safe, dark, false, "white")
            assertThat(bright.body().hasAttr("data-email-reader-local-gradient")).isTrue()
            assertThat(bright.getElementById("link")!!.childrenSize()).isEqualTo(0)
            val overlay = projected(safe, dark, false, "white", "background-color:rgba(255,255,255,.8)")
            assertThat(overlay.getElementById("link")!!.select("span[style*=background-color]").size).isEqualTo(1)
        }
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
    fun forcedProjectionBacksInkWhenAnyGradientStopIsUnprovenAndOriginalKeepsSenderPaint() {
        val known = listOf(
            "linear-gradient(to right,#111 0%,rgb(34,34,34) 100%)",
            "linear-gradient(to bottom left,#123f 0 10%,rgb(17, 32, 51) 100%)",
            "linear-gradient(to right top,#111111ff 0%,#222 100%)",
            "linear-gradient(calc(90deg / 2),#111,#222)",
            "linear-gradient(" + List(16) { "#111" }.joinToString(",") + ")",
        )
        val deferred = listOf(
            "linear-gradient(to right,#111 0%,#222 1%,currentColor 2%,currentColor 100%)",
            "linear-gradient(#111,#222,var(--end))",
            "linear-gradient(#111,#222,transparent)",
            "linear-gradient(#111,#222,rgba(34,34,34,.999))",
            "linear-gradient(#111,#222,#222222fe)",
            "linear-gradient(to left right,#111,#222)",
            "linear-gradient(to bottom bottom,#111,#222)",
            "linear-gradient(calc(90deg / 0),#111,#222)",
            "linear-gradient(calc(90deg / -0.000),#111,#222)",
            "linear-gradient(calc(90deg / infinity),#111,#222)",
            "linear-gradient(calc(90deg / 2px),#111,#222)",
            "linear-gradient(#111 1banana,#222)",
            "linear-gradient(#111 5,#222)",
            "linear-gradient(#111,#222,rgb(3,4 / 5))",
            "linear-gradient(#111,#222,rgb(3 4, 5))",
            "linear-gradient(" + "#111,".repeat(700) + "#222)",
            "linear-gradient(" + List(16) { "#111" }.joinToString(",") + ",#fff)",
        )
        for (gradient in deferred + known) {
            val body = """<html><head></head><body><h2 id="label" dir="rtl" style="--end:#fff;color:#fff;
                padding-inline:23px;--paper:#fff;background-color:var(--paper);background-image:$gradient">עדכון</h2></body></html>"""
            for (dark in listOf(false, true)) for (original in listOf(false, true)) {
                val projection = NativeReaderProjection(body, NativeColorScheme.fallback(dark), dark, "--quote", original)
                val doc = Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
                assertThat(doc.body().hasAttr("data-email-reader-local-gradient")).isTrue()
                val label = doc.getElementById("label")!!
                assertThat(label.attr("style").contains(gradient)).isTrue()
                assertThat(label.attr("style").contains("padding-inline:23px")).isTrue()
                assertThat(label.attr("dir")).isEqualTo("rtl")
                assertThat(label.text()).isEqualTo("עדכון")
                if (original || gradient in known) {
                    assertThat(label.childrenSize()).isEqualTo(0)
                } else {
                    val span = label.children().single()
                    val ink = lastColor(label, "color")
                    val backing = lastColor(span, "background-color")
                    assertThat(ColorUtils.calculateContrast(ink, backing) >= 4.5).isTrue()
                }
            }
        }
    }

    @Test
    fun interveningPaintBacksOnlyAffectedTextAndOriginalRestoresEverySenderStyle() {
        val gradient = "background:linear-gradient(calc(90deg / 2),#112,#223);color:#fff;--clear:transparent"
        val senders = mapOf(
            "container" to gradient,
            "covered" to "background-color:rgba(255,255,255,.8)",
            "affected" to "",
            "neighbor" to "background:none",
            "transparent" to "background-color:#0000",
            "variable" to "background:var(--clear)",
            "longhand" to "background-color:var(--clear)",
            "replaced" to gradient,
        )
        val html = """<html><head></head><body><div id="container" style="$gradient">
            <div id="covered" style="${senders.getValue("covered")}"><b id="affected">Harbor</b>
            <b id="replaced" style="$gradient">Arrival</b></div>
            <span id="neighbor" style="background:none">Forecast</span>
            <span id="transparent" style="background-color:#0000">Town</span>
            <span id="variable" style="${senders.getValue("variable")}">Pier</span>
            <span id="longhand" style="${senders.getValue("longhand")}">Docks</span></div></body></html>"""
        for (dark in listOf(false, true)) for (original in listOf(false, true)) {
            val projection = NativeReaderProjection(html, NativeColorScheme.fallback(dark), dark, "--quote", original)
            val doc = Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
            for ((id, style) in senders) {
                val el = doc.getElementById(id)!!
                if (original) assertThat(el.attr("style")).isEqualTo(style)
                if (id == "container" || id == "covered") continue
                if (!original && id == "affected") {
                    val backing = lastColor(el.children().single(), "background-color")
                    assertThat(ColorUtils.calculateContrast(lastColor(el, "color"), backing) >= 4.5).isTrue()
                } else {
                    assertThat(el.childrenSize()).isEqualTo(0)
                }
            }
        }
    }

    @Test
    fun partiallyTiledGradientBacksItsCenteredLinkAndKeepsFullCoverageControls() {
        val gradient = "linear-gradient(to right,#09274d,#004963)"
        val common = "--paper:#fff;background-color:var(--paper);background-image:$gradient;text-align:center"
        val html = """<html><head><style>.part{background-size:20% 100%;background-repeat:no-repeat}</style></head><body>
            <div class="part" style="$common"><a id="partial" href="#detail" style="color:white">HARBOR</a></div>
            <div style="$common;background-repeat:no-repeat;background-position:260px 0"><a id="offset" style="color:white">HARBOR</a></div>
            <div style="$common;background-repeat:no-repeat;background-position-x:260px"><a id="axis" style="color:white">HARBOR</a></div>
            <div style="$common;background-repeat:no-repeat;background-position:50% 50%"><a id="center" style="color:white">Beacon</a></div>
            <div style="$common"><a id="full" href="#forecast" style="color:white">Forecast</a></div>
            <div class="part" style="$common;background-size:100% 100%"><a id="fullSize" style="color:white">Pier</a></div>
            <div class="part" style="$common;background-repeat:repeat"><a id="tiled" style="color:white">Docks</a></div>
            <div class="part" style="background:$gradient"><a id="reset" style="color:white">Arrival</a></div></body></html>"""
        for (dark in listOf(false, true)) for (original in listOf(false, true)) {
            val projection = NativeReaderProjection(html, NativeColorScheme.fallback(dark), dark, "--quote", original)
            val doc = Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
            assertThat(doc.body().hasAttr("data-email-reader-local-gradient")).isTrue()
            val link = doc.getElementById("partial")!!
            assertThat(link.attr("href")).isEqualTo("#detail")
            assertThat(link.text()).isEqualTo("HARBOR")
            if (original) assertThat(link.parent()!!.attr("style")).isEqualTo(common)
            for (id in listOf("partial", "offset", "axis")) {
                val affected = doc.getElementById(id)!!
                if (original) {
                    assertThat(affected.childrenSize()).isEqualTo(0)
                } else {
                    assertThat(affected.childrenSize()).isEqualTo(1)
                    assertThat(lastColor(affected, "color")).isEqualTo(0xffffffff.toInt())
                    assertThat(lastColor(affected.children().single(), "background-color")).isEqualTo(0xff000000.toInt())
                }
            }
            for (id in listOf("full", "fullSize", "tiled", "reset", "center")) {
                assertThat(doc.getElementById(id)!!.childrenSize()).isEqualTo(0)
            }
        }
    }

    @Test
    fun inheritedGradientProofRespectsEachLinksInkImageAndCoverage() {
        val source = """<html><head><style>
            .card{--sea:linear-gradient(to right,#09274d,#004963);background-image:var(--sea);background-color:white}
            .light{--sea:linear-gradient(to right,#fff,#e4ffff)}
            .partial{background-size:20% 100%;background-repeat:no-repeat}
            .card a{color:white}
            </style></head><body>
            <div class="card"><a href="#navy">Harbor</a><a href="#navyAgain">Arrival</a>
            <a href="#wrongInk" style="color:black">Bell</a><a href="#restored">Forecast</a></div>
            <div class="card light"><a href="#wrongImage">Noon</a><a href="#black" style="color:black">Clock</a>
            <a href="#translucent" style="color:rgba(0,0,0,.75)">Pier</a></div>
            <div class="card"><a href="#full">Ship</a>
            <span style="background-color:rgba(255,255,255,.5)"><a href="#overlay">Map</a></span></div>
            <div class="card partial"><a href="#partial">Wake</a></div>
            <div class="card"><a href="#fullAgain">Sail</a></div></body></html>"""
        val backing = mapOf("wrongInk" to -1, "wrongImage" to 0xff000000.toInt(), "translucent" to -1,
            "overlay" to 0xff000000.toInt(), "partial" to 0xff000000.toInt())
        for (dark in listOf(false, true)) for (original in listOf(false, true)) {
            val projection = NativeReaderProjection(source, NativeColorScheme.fallback(dark), dark, "--quote", original)
            val doc = Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
            val links = doc.select("a")
            assertThat(links.map { it.attr("href") }).isEqualTo(
                listOf("#navy", "#navyAgain", "#wrongInk", "#restored", "#wrongImage", "#black", "#translucent",
                    "#full", "#overlay", "#partial", "#fullAgain"))
            for (link in links) {
                val expected = backing[link.attr("href").removePrefix("#")]
                if (original || expected == null) assertThat(link.childrenSize()).isEqualTo(0)
                else {
                    assertThat(link.childrenSize()).isEqualTo(1)
                    assertThat(lastColor(link.child(0), "background-color")).isEqualTo(expected)
                }
            }
        }
    }

    @Test
    fun exposedNeutralGradientFallbackUsesSelectedSurfaceWhileTheInkStaysBackedAcrossTheEdge() {
        val gradient = "linear-gradient(to right,#09274d,#004963)"
        val common = "background-image:$gradient;background-size:50% 100%;background-repeat:no-repeat;text-align:center"
        fun card(id: String, fill: String, extra: String = "") =
            """<div id="$id" style="--paper:$fill;background-color:var(--paper);$common;$extra"><a href="#$id" style="color:white">HARBOR</a></div>"""
        val source = "<html><head></head><body>" + card("white", "#fff") + card("black", "#111") +
            card("brand", "#eed484") + card("blend", "#fff", "background-blend-mode:multiply") +
            card("alpha", "rgba(255,255,255,.999)") + card("full", "#fff", "background-size:100% 100%") +
            card("unknown", "#fff", "background-image:linear-gradient(to left right,#111,#222)") + "</body></html>"
        for (dark in listOf(false, true)) for (original in listOf(false, true)) {
            val colors = NativeColorScheme.fallback(dark)
            val projection = NativeReaderProjection(source, colors, dark, "--quote", original)
            val doc = Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
            for (id in listOf("white", "black", "brand", "blend", "alpha", "full", "unknown")) {
                val card = doc.getElementById(id)!!
                val link = card.selectFirst("a")!!
                val sender = Jsoup.parse(source).getElementById(id)!!
                val changed = !original && id == (if (dark) "white" else "black")
                if (changed) {
                    val fallback = card.attr("style").split(';').last { it.substringBefore(':').trim() == "background-color" }
                        .substringAfter(':').substringBefore('!').trim()
                    val expected = "#" + Integer.rotateLeft(colors.background, 8).toUInt().toString(16).padStart(8, '0')
                    assertThat(fallback).isEqualTo(expected)
                    assertThat(card.attr("style").contains("background-image:$gradient")).isTrue()
                } else assertThat(card.attr("style")).isEqualTo(sender.attr("style"))
                assertThat(link.attr("href")).isEqualTo("#$id")
                if (original || id == "full") {
                    assertThat(link.childrenSize()).isEqualTo(0)
                } else {
                    assertThat(lastColor(link, "color")).isEqualTo(0xffffffff.toInt())
                    assertThat(lastColor(link.children().single(), "background-color")).isEqualTo(0xff000000.toInt())
                }
            }
        }
    }

    @Test
    fun gradientWithReadableEndpointsStillGuardsTheInkOverIntermediateColors() {
        for ((ink, gradient) in listOf(
            "#767676" to "linear-gradient(black,white)",
            "black" to "linear-gradient(#ff0000,#00ff00)",
        )) {
            val html = "<html><head></head><body><p id='copy' style='color:$ink;background-image:$gradient'>Update</p></body></html>"
            for (dark in listOf(false, true)) {
                val projected = NativeReaderProjection(html, NativeColorScheme.fallback(dark), dark, "--quote").layoutSource()
                val copy = Jsoup.parse(ExtendedMessageDocument.prepare(projected).html).getElementById("copy")!!
                val backing = lastColor(copy.children().single(), "background-color")
                assertThat(ColorUtils.calculateContrast(lastColor(copy, "color"), backing) >= 4.5).isTrue()
            }
        }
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
