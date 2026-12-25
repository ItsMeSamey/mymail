package app.smallthings.email.legacy.view

import android.app.Activity
import android.os.Looper
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import org.jsoup.Jsoup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** Pause just the asynchronous text preparation. The real view owns ticket and commit checks. */
@Implements(NativeMessageBodyView::class, isInAndroidSdk = false)
open class ManualBodyWorker : org.robolectric.shadows.ShadowViewGroup() {
    @RealObject private lateinit var body: NativeMessageBodyView
    internal var preview: NativeBodySubmission? = null

    @Implementation
    protected fun renderPreview(html: String, ready: () -> Unit) {
        val ticket = ReflectionHelpers.getField<Long>(body, "previewTicket")
        preview = NativeBodySubmission(html, ticket) { error -> if (error == null) ready() }
    }
}

internal class NativeBodySubmission(
    val html: String,
    val identity: Any,
    private val complete: (Throwable?) -> Unit,
) {
    fun finish(error: Throwable? = null) = complete(error)
    override fun equals(other: Any?) = other is NativeBodySubmission && identity == other.identity
    override fun hashCode() = identity.hashCode()
}

internal fun NativeMessageBodyView.submission(): NativeBodySubmission? {
    if (hasPreview) {
        val ticket = ReflectionHelpers.getField<Long>(this, "previewTicket")
        return (Shadow.extract<Any>(this) as? ManualBodyWorker)?.preview?.takeIf { it.identity == ticket }
    }
    val resolver = ReflectionHelpers.getField<ReaderImageResolver?>(this, "imageResolver") ?: return null
    val projection = ReflectionHelpers.getField<NativeReaderProjection?>(this, "readerProjection") ?: return null
    return NativeBodySubmission(projection.source, resolver) { error ->
        fun current() = ReflectionHelpers.getField<ReaderImageResolver?>(this, "imageResolver") === resolver
        fun browser() = ReflectionHelpers.getField<ExtendedMessageView?>(this, "extendedView")
        val deadline = System.nanoTime() + 10_000_000_000L
        fun hasText() = ReflectionHelpers.getField<android.widget.TextView?>(this, "readableView") != null
        while (current() && !hasText() && browser() == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(4)
        }
        if (current() && !hasText()) {
            val web = checkNotNull(browser())
            if (error == null) {
                web.webViewClient.onPageCommitVisible(web, shadowOf(web).lastLoadDataWithBaseURL.baseUrl)
            } else {
                ReflectionHelpers.callInstanceMethod<Unit>(web, "finish",
                    ReflectionHelpers.ClassParameter.from(Throwable::class.java, error))
            }
        }
    }
}

internal val NativeMessageBodyView.allowsPictures: Boolean
    get() = ReflectionHelpers.getField(this, "extendedImagesAllowed")

class NativeMessageBodyViewTest : RobolectricTest() {
    @Test fun selectedProjectionRequiresItsSourcePaletteDarkModeAndOriginalColorChoice() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val host = activity.get()
            val colors = host.nativeReaderPalette()
            val html = "<html><body><p>Authored foreground</p></body></html>"
            val body = NativeMessageBodyView(host)
            body.configure(WebViewConfig(false, true, 100), originalColors = false)
            fun reused(candidate: NativeReaderProjection, source: String = html): Boolean {
                candidate.layoutSource()
                body.seedPressedProjection(candidate)
                body.displayExtended(source, WebViewConfig(false, true, 100), null, { null }, false, { false }, {}) {}
                assertThat(body.allowsPictures).isFalse()
                return ReflectionHelpers.getField<NativeReaderProjection>(body, "readerProjection") === candidate
            }
            val ready = NativeReaderProjection.capture(host, html, colors, false, false)
            assertThat(reused(ready)).isTrue()
            assertThat(reused(ready, String(html.toCharArray()))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors.copy(primary = colors.primary xor 1), false, false))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors, true, false))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors, false, true))).isFalse()
            body.retire()
        }
    }

    @Config(instrumentedPackages = ["app.smallthings.email.legacy.view"], shadows = [ManualBodyWorker::class])
    @Test fun previewOwnsNeitherProviderAndRetirementRejectsLateCompletion() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            var completions = 0
            body.displayPreview("<b>first</b>") { completions++ }
            val first = checkNotNull(body.submission())
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            assertThat(body.childCount).isEqualTo(0)
            assertThat(body.allowsPictures).isFalse()
            body.displayPreview("<b>second</b>") { completions++ }
            first.finish()
            assertThat(body.committedPreview).isNull()
            assertThat(completions).isEqualTo(0)
            val second = checkNotNull(body.submission())
            second.finish()
            assertThat(body.committedPreview).isNotNull()
            assertThat(completions).isEqualTo(1)
            body.retire()
            second.finish()
            assertThat(body.submission()).isNull()
            assertThat(body.hasPreview).isFalse()
            assertThat(body.committedPreview).isNull()
            assertThat(completions).isEqualTo(1)
        }
    }

    @Test fun pictureOnlyPreviewCompletesWithoutFetchingPictures() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            activity.get().setContentView(body)
            var ready = 0
            body.displayPreview("""<img src="https://example.invalid/picture">""") { ready++ }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ready == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            assertThat(ready).isEqualTo(1)
            val label = body.getChildAt(0) as android.widget.TextView
            assertThat(label.text.isNotBlank()).isTrue()
            assertThat(label.text.contains("example.invalid")).isFalse()
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            body.retire()
        }
    }

    @Test fun passivePreviewDisplaysReadableTextWithoutInteractiveLinksOrImageAccess() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            activity.get().setContentView(body)
            var ready = 0
            body.displayPreview(
                """<a href="https://example.invalid/route">Route details</a>
                   <img src="https://example.invalid/map" alt="Station map">""",
            ) { ready++ }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ready == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            assertThat(ready).isEqualTo(1)
            assertThat(body.childCount).isEqualTo(1)
            val label = body.getChildAt(0) as android.widget.TextView
            assertThat(label.text.contains("Route details")).isTrue()
            assertThat(label.isTextSelectable).isFalse()
            val text = label.text
            assertThat(text is android.text.Spanned &&
                text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java).isNotEmpty()).isFalse()
            assertThat(text.contains("example.invalid")).isFalse()
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            body.retire()
            assertThat(body.childCount).isEqualTo(0)
        }
    }

    @Test fun grantingImagesPreservesTheDocumentAndNeverGrantsTheNextMessage() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            body.displayExtended("first", WebViewConfig(false, true, 100), null, { null }, false, { true }, {}) {}
            val first = checkNotNull(body.submission())
            body.showPictures()
            body.showPictures()
            assertThat(body.allowsPictures).isTrue()
            assertThat(body.submission()).isEqualTo(first)
            body.displayExtended("second", WebViewConfig(false, true, 100), null, { null }, false, { true }, {}) {}
            assertThat(body.allowsPictures).isFalse()
            assertThat(body.submission()?.html).isEqualTo("second")
            body.retire()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class AuthoredNewsletterThemeTest {
    private fun project(body: String, dark: Boolean, css: String = "") = Jsoup.parse(
        NativeReaderProjection(
            "<html><head><style>$css</style></head><body>$body</body></html>",
            readerPaletteFixture(dark), dark, "--quote",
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

class InheritedLinkContrastTest {
    @Test
    fun linkWithItsOwnBackingInheritsThePaintedParentColorUntilCorrected() {
        val paper = 0xffffffff.toInt()
        val ink = 0xff101010.toInt()
        val source = """<html><body><p style="color:#fafafa;background-color:white">Booking
            <a href="#change" style="background-color:#444;--copy:inherit;color:var(--copy)"><b>Change</b></a>
            </p></body></html>"""
        val match = Jsoup.parse(AuthoredNewsletterTheme.project(source, false, paper, ink, ink, 0xff0055aa.toInt()))
        val parent = match.selectFirst("p")!!
        assertEquals("#767676ff", parent.attr("style").substringAfterLast("color:").substringBefore(' '))
        assertEquals("#fafafaff", parent.selectFirst("b")!!.attr("style").substringAfterLast("color:").substringBefore(' '))
    }

    @Test
    fun inheritedLinkInkIsCheckedAgainstItsCellAndTheDefaultLinkKeepsItsOwnColor() {
        val white = 0xffffffff.toInt()
        val black = 0xff000000.toInt()
        for (dark in listOf(false, true)) {
            val paper = if (dark) black else white
            val faint = if (dark) 0xff080808.toInt() else 0xfffafafa.toInt()
            val readable = if (dark) white else black
            fun rgb(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
            for (keyword in listOf("inherit", "unSet", "currentColor")) {
                val source = """<html><body><table><tr>
                    <td style="background-color:${rgb(paper)};color:${rgb(faint)}"><a href="#change" style="color:$keyword"><b>Change booking</b></a></td>
                    <td style="background-color:${rgb(paper)};color:${rgb(readable)}"><a href="#keep" style="color:$keyword">Keep booking</a></td>
                    <td style="background-color:${rgb(paper)};color:${rgb(faint)}"><a href="#default">Details</a></td>
                    </tr></table></body></html>"""
                val match = Jsoup.parse(AuthoredNewsletterTheme.project(source, dark, paper, readable, readable, readable))
                val repaired = match.selectFirst("a[href=#change] b")!!
                val expected = rgb(ReaderTextContrast.foreground(faint, paper)) + "ff"
                assertEquals(expected, repaired.attr("style").substringAfterLast("color:").substringBefore(' '))
                assertFalse(match.selectFirst("a[href=#keep]")!!.attr("style").contains("!important"))
                assertFalse(match.selectFirst("a[href=#default]")!!.hasAttr("style"))
                val original = Jsoup.parse(AuthoredNewsletterTheme.project(source, dark, paper, readable, readable, readable, true))
                assertFalse(original.selectFirst("a[href=#change] b")!!.hasAttr("style"))
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMessageHtmlThemeTest {
    @Test
    fun provenProseBodyExposesUnderlyingSurfaceAndUsesCurrentReaderInkInBothThemes() {
        for (dark in listOf(false, true)) {
            val colors = readerPaletteFixture(dark).copy(onSurface = 0xff123456.toInt())
            val rule = NativeMessageHtmlTheme.readerCanvas(colors, darkAuthoredDocument = dark)
                .substringAfter("html[data-email-reader] body[data-email-reader-prose-canvas] {", missingDelimiterValue = "")
                .substringBefore('}')
            assertTrue(rule.contains("background-color: transparent;"))
            assertTrue(rule.contains("color: #123456ff;"))
        }
    }

    @Test
    fun authorAccentMixUsesTheActiveDarkPaletteAndRemainsReadable() {
        val selector = """[data-email-reader-neutral="accent"] {"""
        val guard = "@supports (color: color-mix(in srgb, black 50%, white)) {"
        fun mixShare(css: String, onSurface: String): Int {
            val fallback = css.substringBefore(guard)
            assertTrue("Unsupported color-mix needs unconditional native accent ink", fallback.contains(selector))
            fun depth(fragment: String) = fragment.count { it == '{' } - fragment.count { it == '}' }
            assertTrue(depth(fallback.substringBefore(selector)) == 0 && depth(fallback) == 0)
            assertTrue(css.split(selector).size == 3 && depth(css) == 0)
            val fallbackRule = fallback.substringAfter(selector).substringBefore('}').trim()
            assertTrue(fallbackRule == "color: $onSurface !important;")
            assertFalse(fallback.contains("color: color-mix("))
            val guarded = css.substringAfter(guard, "").trimStart()
            assertTrue(guarded.startsWith(selector))
            val rule = guarded.substringAfter(selector).substringBefore('}')
            assertTrue(guarded.substringAfter('}').trimStart().startsWith("}"))
            assertTrue(rule.contains("color: color-mix(in srgb, var(--smallthings-email-reader-accent)"))
            assertTrue(rule.contains(", $onSurface) !important;"))
            val percentage = checkNotNull(Regex("""var\(--smallthings-email-reader-accent\) (\d+)%""").find(rule))
            return percentage.groupValues[1].toInt()
        }
        for (background in listOf(0xff000000.toInt(), 0xff203040.toInt())) {
            val scheme = readerPaletteFixture(true).copy(background = background, onSurface = 0xffe8e3e1.toInt())
            val css = NativeMessageHtmlTheme.readerCanvas(scheme, darkAuthoredDocument = true)
            val share = mixShare(css, "#e8e3e1ff")
            assertTrue(share in 1..99)
            val blackMix = androidx.core.graphics.ColorUtils.blendARGB(scheme.onSurface, 0xff000000.toInt(), share / 100f)
            for (blue in intArrayOf(0xff0000ff.toInt(), 0xff000019.toInt())) {
                val result = androidx.core.graphics.ColorUtils.blendARGB(scheme.onSurface, blue, share / 100f)
                assertTrue(result != scheme.onSurface && (result and 255) > (blackMix and 255))
                assertTrue(result ushr 8 == blackMix ushr 8)
                assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(result, background) >= 4.5)
            }
            assertFalse(NativeMessageHtmlTheme.readerCanvas(scheme).contains(selector))
            val transparent = scheme.copy(background = background and 0x00ffffff)
            assertFalse(NativeMessageHtmlTheme.readerCanvas(transparent, darkAuthoredDocument = true).contains(selector))
        }
        val grained = readerPaletteFixture(true).copy(
            background = 0xff000000.toInt(), onSurface = 0xffc8c8c8.toInt(),
        )
        val share = mixShare(NativeMessageHtmlTheme.readerCanvas(grained, true), "#c8c8c8ff")
        val author = 0xff000019.toInt()
        val actual = androidx.core.graphics.ColorUtils.blendARGB(grained.onSurface, author, share / 100f)
        // Full-strength grain over black peaks at RGB 17, independently of any raised surface.
        assertTrue(share > 0 && androidx.core.graphics.ColorUtils.calculateContrast(actual, 0xff111111.toInt()) >= 4.5)
        // This native text is readable on black, but even the 20% worst-case mix would fall short.
        val lowHeadroom = readerPaletteFixture(true).copy(
            background = 0xff000000.toInt(), onSurface = 0xff787878.toInt(),
        )
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(lowHeadroom.onSurface, lowHeadroom.background) >= 4.5)
        assertTrue(mixShare(NativeMessageHtmlTheme.readerCanvas(lowHeadroom, darkAuthoredDocument = true), "#ffffffff") == 0)
    }

    @Test
    fun readerCanvasPreservesLeadingZeroesHighBitsAndAlphaInCssByteOrder() {
        val cases = mapOf(
            0x00000000 to "#00000000",
            0xff000001.toInt() to "#000001ff",
            0x0080f00a to "#80f00a00",
            0x7fffffff to "#ffffff7f",
            0x80000000.toInt() to "#00000080",
        )
        for ((argb, expected) in cases) {
            val colors = readerPaletteFixture(false).copy(onSurface = argb)
            val canvas = NativeMessageHtmlTheme.readerCanvas(colors)
            assertTrue(canvas.contains("color: $expected;"))
        }
    }

    @Test
    fun generatedPlainTextGetsReaderGuttersWithoutChangingAuthoredOrPreviewContent() {
        val colors = readerPaletteFixture(false)
        val canvas = NativeMessageHtmlTheme.readerCanvas(colors)
        val generated = NativeMessageHtmlTheme.css(colors, "--quote", readerDarkTheme = false)
        val pre = """<pre class="plain-text"><div dir="auto">A &amp; B</div></pre>"""
        fun reader(prefix: String, content: String) = MessageHtmlThemeSlot.projectReader(
            "<html><head>$prefix</head><body>$content</body></html>", canvas,
        ) { generated }
        val gutter = "padding-inline: 16px;"
        val plain = reader(MessageHtmlThemeSlot.HEAD_PREFIX_HTML, pre)
        assertTrue(plain.contains(gutter))
        assertTrue(plain.contains("font-family: sans-serif;"))
        assertTrue(plain.contains("pre { font-family: inherit; white-space: pre-wrap; overflow-wrap: anywhere; }"))
        assertTrue(plain.endsWith("<body>$pre</body></html>"))
        val authored = reader("", pre)
        assertFalse(authored.contains("pre { font-family: inherit;"))
        assertTrue(canvas.contains(":where([data-email-reader-prose])"))
        assertTrue(authored.endsWith("<body>$pre</body></html>"))
        assertFalse(NativeMessageHtmlTheme.css(colors, "--quote").contains(gutter))
    }

    @Test
    fun generatedColorSchemeMatchesTheWindowWhileAuthoredHtmlKeepsItsOwn() {
        for (dark in listOf(false, true)) {
            val colors = readerPaletteFixture(dark)
            val generated = NativeMessageHtmlTheme.css(colors, "--quote", readerDarkTheme = dark)
            assertTrue(generated.contains("color-scheme: ${if (dark) "dark" else "light"};"))
            assertTrue(generated.contains("background-color: transparent;"))
            assertFalse(NativeMessageHtmlTheme.readerCanvas(colors).contains("color-scheme"))
        }
    }

    private fun withoutTextEdgeOverrides(css: String): String {
        var remaining = css
        for (side in listOf("left", "right")) {
            val rule = "[data-email-reader-text-edge=$side],[data-email-reader-text-edge=both]{padding-$side:16px!important}"
            assertTrue(css.contains(rule))
            remaining = remaining.replace(rule, "")
        }
        return remaining
    }

    @Test
    fun lightSimplePaperExposesOnlyTheBackdropAndPreservesAuthoredInk() {
        val colors = readerPaletteFixture(false)
        val css = NativeMessageHtmlTheme.readerCanvas(colors)
        val rule = "[data-email-reader-light-paper] { background-color: transparent !important; }"
        assertTrue(css.contains(rule))
        assertFalse(withoutTextEdgeOverrides(css).replace(rule, "").contains("!important"))
        assertFalse(css.contains("data-email-reader-neutral"))
        assertFalse(css.contains("data-email-reader-white-paper"))
    }

    @Test
    fun darkAuthoredCanvasUsesNativeColorsOnlyForProvenWhitePaper() {
        val colors = readerPaletteFixture(true).copy(
            background = 0xff123456.toInt(),
            onSurface = 0xfffedcba.toInt(),
        )
        val dark = NativeMessageHtmlTheme.readerCanvas(colors, darkAuthoredDocument = true)
        val default = NativeMessageHtmlTheme.readerCanvas(colors)
        val paper = dark.substringAfter("data-email-reader-white-paper")
        assertTrue(paper.contains("background-color: #123456ff !important;"))
        assertTrue(paper.contains("color: #fedcbaff;"))
        assertFalse(paper.contains("#654321ff"))
        assertTrue(dark.indexOf("data-email-reader-ink") < dark.indexOf("data-email-reader-white-paper"))
        assertFalse(default.contains("data-email-reader-white-paper"))
        assertFalse(withoutTextEdgeOverrides(default).replace("[data-email-reader-light-paper] { background-color: transparent !important; }", "").contains("!important"))
        assertTrue(dark.contains("""body[data-email-reader-neutral="canvas"]"""))
        val backdrop = dark.substringAfter("""[data-email-reader-neutral="backdrop"] {""").substringBefore('}')
        assertTrue(backdrop.contains("background-color: transparent !important;"))
        assertTrue(backdrop.contains("color: #fedcbaff !important;"))
        assertTrue(dark.contains("""[data-email-reader-neutral="paper"]"""))
        assertTrue(dark.contains("color: #fedcbaff !important"))
        assertTrue(dark.contains("""[data-email-reader-neutral="link"]"""))
        assertFalse(default.contains("data-email-reader-neutral"))
        val translucent = NativeMessageHtmlTheme.readerCanvas(
            colors.copy(background = 0x80123456.toInt()), darkAuthoredDocument = true,
        )
        assertFalse(translucent.contains("data-email-reader-white-paper"))
    }

    @Test
    fun `default roles use supplied current scheme including alpha rather than another palette`() {
        val colors = readerPaletteFixture(false).copy(
            background = 0x11010203,
            onBackground = 0x12010203,
            outlineVariant = 0x34040506,
            onSurfaceVariant = 0x56070809,
            primary = 0x780a0b0c,
            tertiary = 0x7a0d0e0f,
        )
        val css = NativeMessageHtmlTheme.css(colors, "--owned-quote-border")
        assertTrue(css.contains("background-color: #01020311;"))
        assertTrue(css.contains("color: #01020312;"))
        assertTrue(css.contains("--owned-quote-border: #04050634;"))
        assertTrue(css.contains("${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}: #07080956;"))
        assertTrue(css.contains("color: #0a0b0c78;"))
        assertTrue(css.contains("color: #0d0e0f7a;"))
    }

    @Test
    fun `default link rules preserve explicit body states and have zero specificity`() {
        val css = NativeMessageHtmlTheme.css(readerPaletteFixture(true), "--owned-quote-border")
        val selectors = Regex("([^{}]+)\\{").findAll(css).map { it.groupValues[1].trim() }.toList()
        assertTrue(selectors.all { it.startsWith(":where(") && it.endsWith(")") })
        assertTrue(css.contains(":where(body:not([link]) a:link:not(:active))"))
        assertTrue(css.contains(":where(body:not([vlink]) a:visited:not(:active))"))
        assertTrue(css.contains(":where(body:not([alink]) a:active)"))
        assertFalse(css.contains("!important"))
        assertFalse(css.contains("url("))
        assertFalse(css.contains("@import"))
    }
}

class ReaderContrastContextTest {
    private fun applyEdits(html: String) = Jsoup.parse(
        AuthoredNewsletterTheme.project(
            html, dark = true, surface = 0xff202020.toInt(), ink = -1,
            mutedInk = 0xffcccccc.toInt(), link = 0xffccddff.toInt(),
        ),
    )

    @Test
    fun directTextDistinguishesAMixedCellFromALinkButton() {
        val doc = applyEdits(
            """<table><tr>
                <td id="button" bgcolor="white"> <!-- padding --> <a href="#button">Open</a> </td>
                <td id="mixed" bgcolor="white"> <!-- padding --> Order <a href="#mixed">Open</a> </td>
            </tr></table>""",
        )
        assertThat(doc.getElementById("button")!!.attr("style").contains("background-color:")).isFalse()
        assertThat(doc.getElementById("mixed")!!.attr("style").contains("background-color:#202020ff !important")).isTrue()
        assertThat(doc.select("a").map { it.attr("href") }).isEqualTo(listOf("#button", "#mixed"))
    }

    @Test
    fun repeatedVariableSpellingUsesEachAncestorsResolvedColor() {
        val doc = applyEdits(
            """<div style="background-color:#801020;--ink:#801020">
                   <span id="dim" style="color:var(--ink)">Order</span></div>
               <div style="background-color:#801020;--ink:white">
                   <span id="clear" style="color:var(--ink)">Order</span></div>""",
        )
        assertThat(doc.getElementById("dim")!!.attr("style").contains("!important")).isTrue()
        assertThat(doc.getElementById("clear")!!.attr("style")).isEqualTo("color:var(--ink)")
    }
}

class ReaderRasterTest {
    @Test
    fun sniffLeavesTheOriginalPositionIntactWithShortReadsAndEof() {
        val gif = "GIF89a".toByteArray(Charsets.US_ASCII)
        for (width in listOf(1, 2, 3, 16)) {
            val source = input(byteArrayOf(7, 8) + gif, width)
            assertEquals(7, source.read())
            assertEquals(8, source.read())
            assertEquals("image/gif", ReaderRaster.sniff(source))
            assertArrayEquals(gif, source.readBytes())
            val incomplete = input(gif.copyOf(5), width)
            assertNull(ReaderRaster.sniff(incomplete))
            assertArrayEquals(gif.copyOf(5), incomplete.readBytes())
        }
    }

    @Test
    fun declaredMimeKeepsAllMatchesButUntypedSniffUsesOriginalPrecedence() {
        val overlap = byteArrayOf(-1, -40, -1, 0) + "ftypavif".toByteArray(Charsets.US_ASCII)
        assertEquals("image/jpeg", ReaderRaster.sniff(input(overlap)))
        assertTrue(ReaderRaster.matches(input(overlap), "image/jpeg"))
        assertTrue(ReaderRaster.matches(input(overlap), "image/avif"))
        assertFalse(ReaderRaster.matches(input(overlap), "image/png"))
        assertFalse(ReaderRaster.matches(input(overlap), "IMAGE/AVIF"))
    }

    @Test
    fun onlyTheFullProbeCanElideLaterReads() {
        val full = object : BufferedInputStream(ByteArrayInputStream("GIF89a1234567890".toByteArray())) {
            var probes = 0
            override fun mark(readLimit: Int) {
                probes++
                super.mark(readLimit)
            }
        }
        assertEquals("image/gif", ReaderRaster.sniff(full))
        assertEquals(1, full.probes)

        val short = object : BufferedInputStream(ByteArrayInputStream("GIF89a".toByteArray())) {
            var probes = 0
            override fun mark(readLimit: Int) {
                probes++
                super.mark(readLimit)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (probes > 1) throw IOException("Provider failed on the next probe")
                return super.read(buffer, offset, length)
            }
        }
        try {
            ReaderRaster.sniff(short)
            org.junit.Assert.fail("A GIF prefix must not skip the intervening failed JPEG probe")
        } catch (error: IOException) {
            assertEquals("Provider failed on the next probe", error.message)
        }
    }

    @Test
    fun avifMajorBrandsDoNotAdmitNewDeclaredMimeAliases() {
        val wire = byteArrayOf(0, 0, 0, 28) + "ftypavis".toByteArray(Charsets.US_ASCII)
        assertTrue(ReaderRaster.matches(input(wire), "image/avif"))
        for (mime in listOf("image/avif-sequence", "image/heif", "image/heic")) {
            val original = input(wire, 1)
            assertFalse(ReaderRaster.matches(original, mime))
            assertArrayEquals(wire, original.readBytes())
        }
        assertNull(ReaderRaster.sniff(input(byteArrayOf(0, 0, 0, 28) + "ftypheic".toByteArray(Charsets.US_ASCII))))
    }

    private fun input(bytes: ByteArray, width: Int = 16): BufferedInputStream =
        object : BufferedInputStream(ByteArrayInputStream(bytes)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(width, length))
        }
}

internal object ReaderTextContrast {
    init { MailNativeLibrary.load() }

    @JvmStatic external fun over(color: Int, backing: Int): Int
    @JvmStatic external fun foreground(ink: Int, backing: Int): Int
}

class UnstyledLinkContrastTest {
    @Test
    fun bareLinkGetsTheProjectedRoleOnlyWhereTheDefaultBrowserInkFails() {
        val link = 0xffd0bcff.toInt()
        val html = """<html><head><style>a.brand {color:#b1efcc}</style></head><body><table><tr>
            <td style="background-color:#080808"><a href="#bare"><b>Details</b></a></td>
            <td style="background-color:#080808"><a href="#brand" class="brand">Brand</a></td>
            <td style="background-color:#080808"><a href="#inline" style="color:#bdffc0">Help</a></td>
            <td style="background-color:#eee"><a href="#readable">Info</a></td>
            </tr></table></body></html>"""
        fun project(source: String, original: Boolean) = Jsoup.parse(
            AuthoredNewsletterTheme.project(source, true, 0xff141218.toInt(), -1, -1, link, original),
        )
        val marker = "data-email-reader-default-link"
        val match = project(html, false)
        assertEquals(listOf("#bare"), match.select("a[$marker]").eachAttr("href"))
        val sheet = match.select("style").joinToString { it.data() }
        assertTrue(sheet.contains(":where(body:not([link]) a[$marker]:link:not(:active)){color:#d0bcffff}"))
        val solid = project("""<p style="background-color:#080808"><a href="#only">Only link</a></p>""", false)
        assertTrue(solid.selectFirst("a")!!.hasAttr(marker))
        assertTrue(!solid.body().hasAttr("data-email-reader-adaptive-paper"))
        assertTrue(project(html, true).select("a[$marker]").isEmpty())
        assertTrue(project(html.replace("<body>", "<body link='#baffba'>"), false).select("a[$marker]").isEmpty())
    }
}
