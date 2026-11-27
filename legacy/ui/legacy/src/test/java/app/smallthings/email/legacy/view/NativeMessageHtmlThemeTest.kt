package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.components.NativeColorScheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMessageHtmlThemeTest {
    @Test
    fun provenProseBodyExposesUnderlyingSurfaceAndUsesCurrentReaderInkInBothThemes() {
        for (dark in listOf(false, true)) {
            val colors = NativeColorScheme.fallback(dark).copy(onSurface = 0xff123456.toInt())
            val rule = NativeMessageHtmlTheme.readerCanvas(colors, darkAuthoredDocument = dark)
                .substringAfter("html[data-email-reader] body[data-email-reader-prose-canvas] {", missingDelimiterValue = "")
                .substringBefore('}')
            assertTrue(rule.contains("background-color: transparent;"))
            assertTrue(rule.contains("color: #123456ff;"))
        }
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
            val colors = NativeColorScheme.fallback(false).copy(onSurface = argb)
            val canvas = NativeMessageHtmlTheme.readerCanvas(colors)
            assertTrue(canvas.contains("color: $expected;"))
        }
    }

    @Test
    fun generatedPlainTextGetsReaderGuttersWithoutChangingAuthoredOrPreviewContent() {
        val colors = NativeColorScheme.fallback(false)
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
        assertTrue(canvas.contains(":where(body[data-email-reader-prose])"))
        assertTrue(authored.endsWith("<body>$pre</body></html>"))
        assertFalse(NativeMessageHtmlTheme.css(colors, "--quote").contains(gutter))
    }

    @Test
    fun generatedColorSchemeMatchesTheWindowWhileAuthoredHtmlKeepsItsOwn() {
        for (dark in listOf(false, true)) {
            val colors = NativeColorScheme.fallback(dark)
            val generated = NativeMessageHtmlTheme.css(colors, "--quote", readerDarkTheme = dark)
            assertTrue(generated.contains("color-scheme: ${if (dark) "dark" else "light"};"))
            assertTrue(generated.contains("background-color: transparent;"))
            assertFalse(NativeMessageHtmlTheme.readerCanvas(colors).contains("color-scheme"))
        }
    }

    @Test
    fun darkAuthoredCanvasUsesNativeColorsOnlyForProvenWhitePaper() {
        val colors = NativeColorScheme.fallback(true).copy(
            background = 0xff123456.toInt(),
            surface = 0xff654321.toInt(),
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
        assertFalse(default.contains("!important"))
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
        val colors = NativeColorScheme.fallback(false).copy(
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
        val css = NativeMessageHtmlTheme.css(NativeColorScheme.fallback(true), "--owned-quote-border")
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
