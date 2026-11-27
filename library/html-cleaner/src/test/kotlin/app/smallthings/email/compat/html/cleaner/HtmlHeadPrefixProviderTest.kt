package app.smallthings.email.compat.html.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlHeadPrefixProviderTest {
    private val prefix = "<!--trusted-prefix--><!--trusted-end-->"
    private val appHead = "<style>.app { margin: 0; }</style>"
    private val base = object : HtmlHeadProvider { override val headHtml = appHead }
    private val withPrefix = object : HtmlHeadPrefixProvider {
        override val headHtml = appHead
        override val headPrefixHtml = prefix
    }

    @Test
    fun `prefix is before authored styles without changing any other sanitized output`() {
        val source = """
            <html><head><style>* { color: red; }</style></head>
            <body style="background: blue" text="green" link="orange" vlink="purple" alink="pink">
            <font color="yellow">Author</font><a href="https://example.test/">link</a></body></html>
        """.trimIndent()
        val expected = HtmlProcessor(setOf("app-root"), base).processForDisplay(source)
        val actual = HtmlProcessor(setOf("app-root"), withPrefix).processGeneratedContentForDisplay(source)
        assertEquals(expected, actual.replace(prefix, ""))
        assertTrue(actual.startsWith("<html><head>$prefix<style>"))
        assertTrue(actual.indexOf("* { color: red; }") < actual.indexOf(".app { margin: 0; }"))
    }

    @Test
    fun `prefix is inserted after sanitizer rejects active markup and sender head comments`() {
        val source = "<html><head>$prefix<script>alert(1)</script>" +
            "<meta http-equiv=\"refresh\" content=\"0;url=https://example.test\"></head>" +
            "<body onload=\"alert(2)\"><img src=\"cid:part1\" onerror=\"alert(3)\">body</body></html>"
        val actual = HtmlProcessor(emptySet(), withPrefix).processGeneratedContentForDisplay(source)
        assertEquals(1, Regex(Regex.escape(prefix)).findAll(actual).count())
        assertFalse(actual.contains("<script"))
        assertFalse(actual.contains("http-equiv"))
        assertFalse(actual.contains("onload"))
        assertFalse(actual.contains("onerror"))
        assertTrue(actual.contains("src=\"cid:part1\""))
    }
    @Test
    fun `only unframed prose receives a reader gutter marker`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        val prose = "<div dir=rtl><p style='text-align:right'>Hello <a href='https://example.test'>link</a></p></div>"
        fun body(html: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(html)).body()
        val marker = "data-email-reader-prose"
        assertTrue(body(prose).hasAttr(marker))
        assertFalse(org.jsoup.Jsoup.parse(processor.processGeneratedContentForDisplay(prose)).body().hasAttr(marker))
        for (source in listOf(
            "<style>@media(max-width:480px){p{padding:4px}}</style>$prose",
            "<div style='padding-inline:20px'>$prose</div>",
            "<a href='https://example.test'><span style='margin:1em'>link</span></a>",
            "<body $marker><table width=100% cellpadding=12><tr><td>$prose</td></tr></table></body>",
            "<div><img src='cid:logo'>$prose</div>",
        )) {
            assertFalse(body(source).hasAttr(marker))
        }
        val withMargin = body("<body marginwidth=24>$prose</body>")
        assertEquals("24", withMargin.attr("marginwidth"))
        assertFalse(withMargin.hasAttr(marker))
    }

    @Test
    fun `common typography and zero margins still leave room for reader gutters`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        fun marked(body: String): Boolean =
            org.jsoup.Jsoup.parse(processor.processForDisplay(body)).body().hasAttr("data-email-reader-prose")

        assertTrue(marked("""<body style="margin: 0"><div style="font-family: 'Open Sans', Arial, sans-serif; line-height: 1.5">Message</div></body>"""))
        assertTrue(marked("""<p style="margin-inline: 0px 0rem; line-height: 140%">Message</p>"""))
        for (style in listOf("margin: 0 auto", "margin-inline: 0 2em", "padding: 1px", "position: absolute",
            "font-family: var(--family)", "line-height: calc(1em + 2px)", "font-family: Arial; width: 90%")) {
            assertFalse(marked("""<div style="$style">Message</div>"""))
        }
        assertFalse(marked("""<body style="margin:0"><div style="font-family:Arial"><table><tr><td>Layout</td></tr></table></div></body>"""))
    }

    @Test
    fun `legacy zero margins permit prose gutters and positive or ambiguous margins keep author layout`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        fun body(attributes: String) =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<body $attributes><p>Mail</p></body>")).body()
        val marker = "data-email-reader-prose"
        for (attributes in listOf("marginwidth=0", "leftmargin=0", "rightmargin=0",
            "marginwidth=00 leftmargin=0 rightmargin=0")) {
            assertTrue(body(attributes).hasAttr(marker))
        }
        for (attributes in listOf("marginwidth=23", "leftmargin=0 rightmargin=23", "marginwidth=23 leftmargin=0",
            "marginwidth=''", "marginwidth=0%", "marginwidth=-0")) {
            assertFalse(body(attributes).hasAttr(marker))
        }
    }

    @Test
    fun `only proven prose inline zero padding adopts a reader gutter`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        fun body(source: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(source)).body()
        val variable = "var(--smallthings-email-reader-prose-gutter, 0px)"
        val root = body("<body style='color:navy;padding:0 0px'><div style='padding:0'>Mail</div></body>")
        assertTrue(root.hasAttr("data-email-reader-prose"))
        assertEquals("color:navy;padding: 0 $variable", root.attr("style"))
        assertEquals("padding:0", root.child(0).attr("style"))
        for (source in listOf("<body style='padding:0'><table><tr><td>Mail</td></tr></table></body>",
            "<style>p{margin:1em}</style><body style='padding:0'><p>Mail</p></body>",
            "<body style='padding:0 3px'><p>Mail</p></body>", "<body style='padding:var(--inset)'>Mail</body>",
            "<body style='padding:0!important'>Mail</body>", "<body style='padding-left:0 0'>Mail</body>")) {
            val preserved = body(source)
            assertFalse(preserved.hasAttr("data-email-reader-prose"))
            assertFalse(preserved.attr("style").contains(variable))
        }
    }

    @Test
    fun `body only zero reset stylesheets retain reader prose gutters`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        val reset = "body { margin: 0; padding: 0 0px; }"
        val content = "<body><p>Delivery update</p></body>"
        fun parse(css: String, body: String = content) =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<head><style>$css</style></head>$body"))

        val positive = parse(reset)
        assertTrue(positive.body().hasAttr("data-email-reader-prose"))
        assertEquals("padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)", positive.body().attr("style"))
        assertEquals(reset, positive.selectFirst("style")?.data())
        assertEquals("Delivery update", positive.body().text())
        val inline = parse(reset, "<body style='color:navy; padding-inline-start:0'><p>Mail</p></body>")
        assertTrue(inline.body().hasAttr("data-email-reader-prose"))
        assertEquals(
            "color:navy;padding-inline-start: var(--smallthings-email-reader-prose-gutter, 0px); " +
                "padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)",
            inline.body().attr("style"),
        )
        val ordinary = org.jsoup.Jsoup.parse(
            HtmlProcessor(setOf("app-root"), base).processForDisplay("<head><style>$reset</style></head>$content"),
        )
        assertFalse(ordinary.body().hasAttr("data-email-reader-prose"))
        assertFalse(ordinary.body().hasAttr("style"))
        assertEquals(reset, ordinary.selectFirst("style")?.data())
        for (css in listOf(
            "body { margin: 0; padding: 1px; }",
            "body { padding: 0 !important; }",
            "$reset p { margin: 0; }",
            "html body { padding: 0; }",
            "body.newsletter { padding: 0; }",
            "body, p { margin: 0; }",
            "@media (min-width: 200px) { $reset }",
        )) {
            val preserved = parse(css)
            assertFalse(css, preserved.body().hasAttr("data-email-reader-prose"))
            assertFalse(css, preserved.body().hasAttr("style"))
            assertEquals(css, preserved.selectFirst("style")?.data())
        }
        val structured = parse(reset, "<body><table><tr><td>Delivery update</td></tr></table></body>")
        assertFalse(structured.body().hasAttr("data-email-reader-prose"))
        assertFalse(structured.body().hasAttr("style"))
    }

    @Test
    fun `solid newsletter paint keeps its authored colors and receives reader prose gutters`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        val css = """
            body { color: #202124 } .newsletter body {background: #fafafa}
            @media(prefers-color-scheme:dark) { .newsletter body {background: #213344; color: #f1f6fa} }
        """.trimIndent()
        fun parse(stylesheet: String = css, body: String = "<body><p>Delivery update</p></body>") =
            org.jsoup.Jsoup.parse(processor.processForDisplay(
                "<!doctype html><html class='newsletter'><head><meta name='color-scheme' content='light dark'>" +
                    "<style>$stylesheet</style></head>$body</html>",
            ))

        val result = parse()
        assertTrue(result.body().hasAttr("data-email-reader-prose"))
        assertFalse(result.body().hasAttr("style"))
        assertEquals("Delivery update", result.body().text())
        assertTrue(result.selectFirst("html")?.hasClass("newsletter") == true)
        assertEquals(css, result.selectFirst("style")?.data())
        assertFalse(result.select("[data-email-reader-ink], [data-email-reader-white-paper]").isNotEmpty())
        for (stylesheet in listOf(
            css + "body { padding: 3px }",
            css.replace(".newsletter", ".newsletter-other"),
            css.replace(".newsletter body", ".newsletter > body"),
            css.replace("prefers-color-scheme:dark", "min-width:480px"),
            css.replace("prefers-color-scheme:dark", "prefers-color-scheme:dark) and (min-width:480px"),
            css.replace("color: #202124", "color: rgb(32,33,36)"),
            css.replace("color: #202124", "color: #202124 !important"),
            css.replace("body { color: #202124 }", "@media(prefers-color-scheme:light) { $css }"),
            css + " ".repeat(8_192),
        )) {
            val preserved = parse(stylesheet)
            assertFalse(stylesheet.take(100), preserved.body().hasAttr("data-email-reader-prose"))
            assertEquals(stylesheet, preserved.selectFirst("style")?.data())
        }
        assertFalse(parse(body = "<body style='padding:3px'><p>Delivery update</p></body>")
            .body().hasAttr("data-email-reader-prose"))
        assertFalse(parse(body = "<body><table><tr><td>Delivery update</td></tr></table></body>")
            .body().hasAttr("data-email-reader-prose"))
        assertFalse(parse(body = "<body><img src='cid:logo'><p>Delivery update</p></body>")
            .body().hasAttr("data-email-reader-prose"))
        fun repeatedProse(count: Int) = "<body>${"<p>Mail</p>".repeat(count)}</body>"
        assertTrue(parse(body = repeatedProse(255)).body().hasAttr("data-email-reader-prose"))
        assertFalse(parse(body = repeatedProse(256)).body().hasAttr("data-email-reader-prose"))
    }

    @Test
    fun `mixed body paint and zero padding resets keep the reader inset`() {
        val processor = HtmlProcessor(setOf("app-root"), withPrefix)
        val marker = "data-email-reader-prose"
        val gutter = "padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)"
        fun parse(vararg stylesheets: String): org.jsoup.nodes.Document {
            val head = stylesheets.joinToString("") { "<style>$it</style>" }
            return org.jsoup.Jsoup.parse(processor.processForDisplay(
                "<html class='newsletter'><head>$head</head><body><p>Delivery update</p></body></html>",
            ))
        }
        val reset = "body { margin: 0; padding: 0 0px }"
        val mixed = "@media (prefers-color-scheme: dark) { .newsletter body { color: #fff; padding: 0 } }"
        val paint = "body { color: #abc }"
        for (stylesheets in listOf(listOf(reset, paint), listOf(mixed), listOf("$paint$reset"))) {
            val rendered = parse(*stylesheets.toTypedArray())
            assertTrue(rendered.body().hasAttr(marker))
            assertEquals(gutter, rendered.body().attr("style"))
            assertEquals(stylesheets, rendered.select("style").take(stylesheets.size).map { it.data() })
        }
        val onlyMargin = parse("body { margin: 0; color: #abc }")
        assertTrue(onlyMargin.body().hasAttr(marker))
        assertFalse(onlyMargin.body().hasAttr("style"))
        assertFalse(parse("@media (prefers-color-scheme: dark) { $reset }").body().hasAttr(marker))
        assertFalse(parse("$reset body { margin: 0 }").body().hasAttr(marker))
        assertFalse(parse("body { padding: 4px; color: #abc }").body().hasAttr(marker))
    }

    @Test
    fun `ordinary sender HTML path never opts in through a prefix-capable provider`() {
        val source = "<html><head><style>body {background: white}</style></head>" +
            "<body><div style=\"background: white\">No authored foreground</div></body></html>"
        val expected = HtmlProcessor(emptySet(), base).processForDisplay(source)
        val actual = HtmlProcessor(emptySet(), withPrefix).processForDisplay(source)
        assertEquals(expected, actual)
        assertFalse(actual.contains(prefix))
    }

}
