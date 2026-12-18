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

    private val bodyReset = "<style>body{margin:0;padding:0}</style>"
    private val mixedResetHeads = listOf("<style></style>$bodyReset", "$bodyReset<style>  </style>")

    private fun mixedResetBody(head: String, content: String) = org.jsoup.Jsoup.parse(
        HtmlProcessor(emptySet(), withPrefix).processForDisplay("<head>$head</head><body>$content</body>"),
    ).body()

    private val noticeCss = ".notice{background:white;color:#222;padding:8px 0 4px}"
    private val noticeSheet = "<style>$noticeCss</style>"

    private fun renderNotice(head: String, content: String = "<p>Dispatch status</p>") =
        org.jsoup.Jsoup.parse(HtmlProcessor(emptySet(), withPrefix).processForDisplay(
            "<!doctype html><html><head><meta name='color-scheme' content='light dark'>$head</head>" +
                "<body><div class='notice' dir='rtl'>$content</div></body></html>",
        ))

    @Test
    fun semanticInlineTextKeepsOneReaderGutterAndPreservesSenderLayout() {
        val marker = "[data-email-reader-prose]"
        for (tag in listOf("kbd", "samp", "var", "tt", "cite", "q", "strike")) {
            val content = "<p>Read <$tag>sample</$tag> here.</p>"
            val body = mixedResetBody("", content)
            assertEquals(tag, listOf(body), body.select(marker))
            assertEquals("sample", body.selectFirst(tag)!!.text())

            val padded = mixedResetBody("", "<div style='padding:0 24px'>$content</div>")
            assertTrue(tag, padded.select(marker).isEmpty())
            assertEquals("padding:0 24px", padded.selectFirst("div")!!.attr("style"))

            val table = mixedResetBody("", "<table width='100%'><tr><td>$content</td></tr></table>")
            assertTrue(tag, table.select(marker).isEmpty())
            assertEquals("100%", table.selectFirst("table")!!.attr("width"))

            val mixed = mixedResetBody("", "<img src='cid:logo'>$content")
            assertTrue(tag, mixed.select(marker).isEmpty())
            assertEquals("cid:logo", mixed.selectFirst("img")!!.attr("src"))
        }
    }

    @Test
    fun paragraphBlockSpacingKeepsOneReaderGutterAndPreservesAuthoredInsets() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        fun render(sheet: String, paragraph: String, inner: String = "שלום mixed text") =
            org.jsoup.Jsoup.parse(processor.processForDisplay(
                "<head>$sheet</head><body dir='rtl'><div><p style='$paragraph'>$inner</p></div></body>",
            )).body()

        for (sheet in listOf("", "<style>p { margin: 0 0 1em; }</style>")) {
            val paragraph = "margin:12px 0 6px; padding-block:2px 3px"
            val body = render(sheet, paragraph)
            assertEquals(listOf(body), body.select("[data-email-reader-prose]"))
            assertEquals("rtl", body.attr("dir"))
            assertEquals(paragraph, body.selectFirst("p")!!.attr("style"))
        }
        for (paragraph in listOf("padding-inline-start:2em", "margin:12px 4px 6px 0",
            "padding-block:1em; writing-mode:vertical-rl", "margin:0 auto", "margin:0!important")) {
            assertTrue(paragraph, render("", paragraph).select("[data-email-reader-prose]").isEmpty())
        }
        for (sheet in listOf("p{margin:0 12px}", "p{padding:1em}", "@media(min-width:30em){p{margin:0}}")) {
            assertTrue(sheet, render("<style>$sheet</style>", "").select("[data-email-reader-prose]").isEmpty())
        }
        val authored = "<table width='100%'><tr><td style='padding:1em'><img src='cid:logo'></td></tr></table>"
        val body = render("<style>p{margin:0 0 1em}</style>", "", authored)
        assertTrue(body.select("[data-email-reader-prose]").isEmpty())
        assertEquals("cid:logo", body.selectFirst("img")!!.attr("src"))
        assertEquals("100%", body.selectFirst("table")!!.attr("width"))
    }

    @Test
    fun emptyPeerStylesPreserveNeutralClassBackdropAndProseGutter() {
        for (head in listOf(noticeSheet, "<style></style>$noticeSheet", "$noticeSheet<style> \t\r\n\u000c</style>",
            "<style></style>".repeat(15) + noticeSheet)) {
            val notice = renderNotice(head)
            val surface = notice.selectFirst(".notice")!!
            assertEquals("canvas", notice.body().attr("data-email-reader-neutral"))
            assertEquals("backdrop", surface.attr("data-email-reader-neutral"))
            assertEquals(listOf(surface), notice.select("[data-email-reader-prose]"))
            assertEquals(listOf(notice.body(), surface), notice.select("[data-email-reader-light-paper]"))
            assertEquals("padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)", surface.attr("style"))
            assertEquals("rtl", surface.attr("dir"))
            assertTrue(notice.head().select("style").any { it.data() == noticeCss })
        }
    }

    @Test
    fun competingStylesAndImageMattesKeepNeutralClassPaperAuthored() {
        for (other in listOf("<style>\u00a0</style>", "<style media='print'></style>", noticeSheet,
            "<style>.notice{color:#154489}</style>", "<style></style>".repeat(16))) {
            val notice = renderNotice(noticeSheet + other)
            assertTrue(notice.select("[data-email-reader-neutral], [data-email-reader-prose], [data-email-reader-light-paper]").isEmpty())
        }
        for (content in listOf("<p>Dispatch</p><img src='cid:logo'>", "<p>Dispatch</p><style></style>")) {
            assertTrue(renderNotice(noticeSheet + "<style></style>", content).select("[data-email-reader-neutral]").isEmpty())
        }
    }

    @Test
    fun emptyStylesAlongsideBodyResetKeepTheProseGutter() {
        val prose = "<p>Dispatch details</p>"
        val marker = "data-email-reader-prose"
        val gutter = "padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)"
        for (other in listOf("<style media='print'></style>", "<style>p{padding:4px}</style>")) {
            assertFalse(mixedResetBody(bodyReset + other, prose).hasAttr(marker))
        }
        assertTrue(mixedResetBody("<style></style>", prose).hasAttr(marker))
        assertEquals(gutter, mixedResetBody(bodyReset, prose).attr("style"))
        for (head in mixedResetHeads) {
            val body = mixedResetBody(head, prose)
            assertTrue(head, body.hasAttr(marker))
            assertEquals(head, gutter, body.attr("style"))
        }
    }

    @Test
    fun emptyStylesAlongsideBodyResetKeepTableBackdropAndAuthorPadding() {
        val cellStyle = "background:#fff;color:#222;padding:8px 12px"
        val table = "<table width='100%' bgcolor='#fff'><tr><td style='$cellStyle'>Dispatch</td></tr></table>"
        val marker = "data-email-reader-neutral"
        for (head in listOf(bodyReset, "<style></style>") + mixedResetHeads) {
            val body = mixedResetBody(head, table)
            val cell = body.selectFirst("td")!!
            assertEquals(head, cellStyle, cell.attr("style"))
            assertTrue(head, body.select("[data-email-reader-prose]").isEmpty())
            assertEquals(head, "backdrop", body.selectFirst("table")!!.attr(marker))
            assertEquals(head, "backdrop", cell.attr(marker))
        }
    }

    @Test
    fun commentOnlyHeadStylesLeaveUnpaddedProseEligibleForOneGutter() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val css = "/* blank */"
        val sample = "<p>First paragraph.</p><p>Second paragraph.</p><p><strong>HTML sample.</strong></p>"
        for (head in listOf("<style>$css</style><style></style>",
            "<style>/* first */ /* p{padding:2em} */</style><style media='screen'>/* second */</style>",
            "<style media='screen'>$css</style><style></style>",
            "<style> </style><style media=' SCREEN '>/* first */ /* { p { padding:2em } } */</style>")) {
            val source = "<head>$head</head><body>$sample</body>"
            val doc = org.jsoup.Jsoup.parse(processor.processForDisplay(source))
            assertEquals(listOf(doc.body()), doc.select("[data-email-reader-prose]"))
            assertFalse(doc.body().hasAttr("style"))
            assertEquals("HTML sample.", doc.selectFirst("strong")!!.text())
            assertEquals(org.jsoup.Jsoup.parse(source).head().select("style").map { it.outerHtml() },
                doc.head().select("style").take(2).map { it.outerHtml() })
            assertTrue(doc.select("[data-email-reader-neutral], [data-email-reader-prose-canvas]").isEmpty())
            val nonReader = HtmlProcessor(emptySet(), base).processForDisplay(source)
            assertTrue(org.jsoup.Jsoup.parse(nonReader).select("[data-email-reader-prose]").isEmpty())
        }
    }

    @Test
    fun commentOnlyScreenGutterPreservesAuthoredLayoutAndUnprovenStyles() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val inert = "<style media='screen'>/* blank */</style>"
        fun document(head: String = inert, body: String = "<body><p>Text</p></body>") =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<head>$head</head>$body"))
        val marker = "[data-email-reader-prose]"
        for (extra in listOf("<style media='print'></style>", "<style title='alternate'></style>",
            "<style media='\u00a0screen'></style>", "<style media='screen\u00a0'></style>",
            "<style media='\u017fcreen'></style>", "<style media='" + " ".repeat(64) + "screen'></style>",
            "<style media='screen'>/* p */ p{padding:12px}</style>", "<style media='screen'>/* open</style>",
            "<style media='screen'>\u00a0</style>", "<style media='screen'>" + " ".repeat(8192) + "</style>")) {
            assertTrue(extra, document(inert + extra).select(marker).isEmpty())
        }
        for (body in listOf("<body style='padding:0 24px'><p>Text</p></body>",
            "<body leftmargin='12'><p>Text</p></body>", "<body><p style='margin:0 12px'>Text</p></body>",
            "<body><table bgcolor='#fff'><tr><td style='padding:8px'>Footer</td></tr></table></body>",
            "<body><p>Text</p><img src='cid:logo'></body>", "<body><p>Text</p><style></style></body>")) {
            assertTrue(body, document(body = body).select(marker).isEmpty())
        }
        assertEquals("padding:0 24px", document(body = "<body style='padding:0 24px'>Text</body>").body().attr("style"))
    }

    @Test
    fun emptyHeadStylesKeepTheSameReaderGutterAsUnstyledProse() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val marker = "data-email-reader-prose"
        val paragraph = "<p>Meet at noon.</p>"
        fun body(head: String, content: String = paragraph, bodyAttrs: String = "") =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<head>$head</head><body$bodyAttrs>$content</body>")).body()

        val empty = "<style></style>"
        // Verify conservative controls first, so the baseline failure identifies the new case.
        for (head in listOf("<style media='print'></style>", "<style media='print'>p{margin:1em}</style>",
            "<style>p { margin-left: 2em }</style>", "<style>/* sender sheet */p{padding:8px}</style>",
            "<style>/* unterminated</style>", "<style>/* blank */\u00a0</style>",
            empty.repeat(17), "<style>" + " ".repeat(8193) + "</style>")) {
            assertFalse(body(head).hasAttr(marker))
        }
        val spacing = "margin:0 20px;padding:0 12px"
        val authored = body(empty, bodyAttrs = " style='$spacing'")
        assertFalse(authored.hasAttr(marker))
        assertEquals(spacing, authored.attr("style"))
        val table = body(empty, "<table width='100%'><tr><td>Full width</td></tr></table>")
        assertTrue(table.select("[$marker]").isEmpty())
        assertEquals("100%", table.selectFirst("table")!!.attr("width"))
        for (head in listOf("", empty, "<style>   </style>", "<style>/* sender sheet */</style>")) {
            val plain = body(head)
            assertTrue("Ordinary prose must retain its reader gutter for head [$head]", plain.hasAttr(marker))
            assertFalse(plain.hasAttr("style"))
        }
    }

    @Test
    fun `neutral newsletter table paper carries dark roles without changing authored layout or MIME links`() {
        val html = """
            <html><head><meta name="color-scheme" content="light dark"></head><body>
              <table id="paper" width="100%" bgcolor="#fafafa" cellpadding="0" cellspacing="0">
                <tr><td id="cell" style="background-color:rgb(255, 255, 255); padding:16px 20px; color:#222">
                  <p id="text" style="color:#333; line-height:1.5">Order confirmation</p>
                  <blockquote>Quoted details</blockquote>
                  <a id="action" href="https://example.invalid/details" style="color:#0055aa">Details</a>
                  <img id="logo" src="cid:fixture-logo" width="48" height="24">
                </td></tr>
                <tr><td id="brand" style="background:#183657;color:#fff">Brand footer</td></tr>
              </table>
            </body></html>
        """.trimIndent()
        fun parse(processor: HtmlProcessor) = org.jsoup.Jsoup.parse(processor.processForDisplay(html))
        val doc = parse(HtmlProcessor(emptySet(), withPrefix))
        val marker = "data-email-reader-neutral"
        for ((id, role) in mapOf("paper" to "paper", "cell" to "paper", "text" to "ink", "action" to "link")) {
            assertEquals(id, role, doc.getElementById(id)?.attr(marker))
        }
        assertEquals("#fafafa", doc.getElementById("paper")?.attr("bgcolor"))
        assertEquals("100%", doc.getElementById("paper")?.attr("width"))
        assertEquals("background-color:rgb(255, 255, 255); padding:16px 20px; color:#222", doc.getElementById("cell")?.attr("style"))
        assertEquals("https://example.invalid/details", doc.getElementById("action")?.attr("href"))
        assertEquals("cid:fixture-logo", doc.getElementById("logo")?.attr("src"))
        assertFalse(doc.getElementById("brand")!!.hasAttr(marker))
        assertFalse(doc.getElementById("logo")!!.hasAttr(marker))
        assertFalse(doc.body().hasAttr("data-email-reader-prose"))
        assertTrue(parse(HtmlProcessor(emptySet(), base)).select("[$marker]").isEmpty())
    }

    @Test
    fun optedInSingleClassWhiteProseUsesTheReaderBackdrop() {
        // The display class is added to body after cleaning and can coincide with the sender's class.
        val processor = HtmlProcessor(setOf("paper"), withPrefix)
        val css = ".paper {background:#fff;color:#000;padding:8px 16px}"
        val source = "<html><head><meta name='color-scheme' content='light dark'><style>$css</style></head>" +
            "<body><div class='paper'>Plain words <a href='https://example.invalid/receipt'>details</a></div></body></html>"
        val document = org.jsoup.Jsoup.parse(processor.processForDisplay(source))
        val marker = "data-email-reader-neutral"
        assertEquals("Sole authored class needs the native backdrop", "backdrop", document.selectFirst("div.paper")!!.attr(marker))
        assertEquals("canvas", document.body().attr(marker))
        assertEquals(css, document.selectFirst("style")!!.data())
        val link = document.selectFirst("a")!!
        assertEquals("link", link.attr(marker))
        assertEquals("https://example.invalid/receipt", link.attr("href"))
        assertTrue(org.jsoup.Jsoup.parse(HtmlProcessor(emptySet(), base).processForDisplay(source)).select("[$marker]").isEmpty())
        assertTrue(org.jsoup.Jsoup.parse(processor.processGeneratedContentForDisplay(source)).select("[$marker]").isEmpty())
    }

    @Test
    fun optedInWhiteInlineCanvasRetainsTheAuthorAccentForDarkProjection() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val source = "<html><head><meta name='color-scheme' content='light dark'></head>" +
            "<body style='background:#fff;color:#000'>Plain words <span style='color:#0000ff'>accent</span></body></html>"
        val document = org.jsoup.Jsoup.parse(processor.processForDisplay(source))
        val marker = "data-email-reader-neutral"
        assertEquals("Inline authored white body needs the native canvas", "canvas", document.body().attr(marker))
        val accent = document.selectFirst("span")!!
        assertEquals("accent", accent.attr(marker))
        assertEquals("color:#0000ff; --smallthings-email-reader-accent: #0000ff", accent.attr("style"))
        assertEquals("accent", accent.text())
        assertEquals("background:#fff;color:#000", document.body().attr("style"))
    }

    @Test
    fun classPaperKeepsTheDeepBlueAccentInsideItsLink() {
        val source = "<head><meta name='color-scheme' content='light dark'>" +
            "<style>.paper{background:white;color:black}</style></head>" +
            "<body><div class='paper'>Receipt <a href='https://example.invalid/details'>" +
            "<span style='color:#000019'>Details</span></a></div></body>"
        val document = org.jsoup.Jsoup.parse(HtmlProcessor(emptySet(), withPrefix).processForDisplay(source))
        val marker = "data-email-reader-neutral"
        assertEquals("Sole linked paper needs the native backdrop", "backdrop", document.selectFirst(".paper")!!.attr(marker))
        val link = document.selectFirst("a")!!
        assertEquals("link", link.attr(marker))
        assertEquals("https://example.invalid/details", link.attr("href"))
        val accent = link.selectFirst("span")!!
        assertEquals("accent", accent.attr(marker))
        assertEquals("color:#000019; --smallthings-email-reader-accent: #000019", accent.attr("style"))
    }

    @Test
    fun onlyOptedInSimplePaperCanExposeTheLightReaderSurface() {
        val meta = "<meta name='color-scheme' content='light dark'>"
        val accent = "<span style='color:#0000ff'>Blue</span>"
        val text = "Words $accent"
        val style = "background:#fff;color:#000"
        val marker = "data-email-reader-light-paper"
        val reader = HtmlProcessor(emptySet(), withPrefix)
        fun marked(head: String, body: String) = org.jsoup.Jsoup.parse(
            reader.processForDisplay("<head>$head</head>$body"),
        ).select("[$marker]").map { it.tagName() }

        assertEquals(listOf("body"), marked(meta, "<body style='$style'>$text</body>"))
        val sheet = "<style>.paper{$style;padding:16px}</style>"
        val wrapper = "<body><div class='paper'>$text</div></body>"
        assertEquals(listOf("body", "div"), marked(meta + sheet, wrapper))

        for ((head, body) in listOf(
            "" to "<body style='$style'>$text</body>",
            meta to "<body style='background:#284768;color:#fff'>$text</body>",
            meta to "<body style='$style'><p>Words</p><img src='cid:logo'></body>",
            meta to "<body style='$style'><div style='background:#284768;color:#fff'>$text</div></body>",
            meta to "<body><table bgcolor='#fff'><tr><td>$text</td></tr></table></body>",
            meta + "<style>.paper{$style}@media (prefers-color-scheme:dark){.paper{background:#222}}</style>" to wrapper,
            "" to "<body $marker><div $marker>$text</div></body>",
        )) {
            assertTrue(body, marked(head, body).isEmpty())
        }
    }

    @Test
    fun unpaintedProseAddsOneGutterWhileKeepingItsAuthoredVerticalPadding() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val marker = "data-email-reader-prose"
        val gutter = "var(--smallthings-email-reader-prose-gutter, 0px)"
        for ((padding, expected) in listOf(
            "8px 0" to "8px $gutter 8px",
            "8px 0 4px" to "8px $gutter 4px",
            "8px 0 4px 0" to "8px $gutter 4px",
        )) {
            val result = org.jsoup.Jsoup.parse(
                processor.processForDisplay("<body dir='rtl' style='padding:$padding'><p>Dispatch details</p></body>"),
            )
            assertEquals("Only the unpainted prose body gets the reader gutter", listOf(result.body()), result.select("[$marker]"))
            assertEquals("padding: $expected", result.body().attr("style"))
            assertEquals("Dispatch details", result.body().text())
        }

        for ((style, body) in listOf(
            "padding:8px 12px 4px" to "<p>Sender inset</p>",
            "padding:8px 0 4px 12px" to "<p>Sender left inset</p>",
            "padding:8px 0 4px;background-image:url(cid:matte)" to "<p>Sender image backdrop</p>",
            "padding:8px 0 4px" to "<table bgcolor='#253749'><tr><td style='color:#fff'>Brand</td></tr></table>",
        )) {
            val result = org.jsoup.Jsoup.parse(processor.processForDisplay("<body style='$style'>$body</body>"))
            assertTrue(result.select("[$marker]").isEmpty())
            assertEquals(style, result.body().attr("style"))
        }
    }

    @Test
    fun optedInSimpleNeutralPaperGetsOneGutterOnItsOwnSurface() {
        val meta = "<meta name='color-scheme' content='light dark'>"
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val marker = "data-email-reader-prose"
        val gutter = "var(--smallthings-email-reader-prose-gutter, 0px)"
        for ((padding, expectedInline) in listOf(
            "" to "",
            ";padding:0" to ";padding: 0 $gutter 0",
            ";padding:8px 0" to ";padding: 8px $gutter 8px",
            ";padding:8px 0 4px" to ";padding: 8px $gutter 4px",
            ";padding:8px 0 4px 0" to ";padding: 8px $gutter 4px",
        )) {
            val css = ".paper{background:#fff;color:#222$padding}"
            val wrapped = "<head>$meta<style>$css</style></head><body>" +
                "<div class='paper' dir='rtl'><p>Delivery update</p></div></body>"
            val paper = org.jsoup.Jsoup.parse(processor.processForDisplay(wrapped))
            val surface = paper.selectFirst("div.paper")!!
            assertEquals("backdrop", surface.attr("data-email-reader-neutral"))
            assertEquals("canvas", paper.body().attr("data-email-reader-neutral"))
            assertEquals("rtl", surface.attr("dir"))
            assertEquals(css, paper.selectFirst("style")!!.data())
            assertEquals("Exactly the accepted wrapper needs a reader gutter", listOf(surface), paper.select("[$marker]"))
            assertEquals(if (padding.isEmpty()) "" else "padding-inline: $gutter", surface.attr("style"))

            val inline = "<head>$meta</head><body style='background:#fff;color:#222$padding'>" +
                "Plain words <span style='color:#0000ff'>accent</span></body>"
            val body = org.jsoup.Jsoup.parse(processor.processForDisplay(inline))
            assertEquals("canvas", body.body().attr("data-email-reader-neutral"))
            assertEquals("accent", body.selectFirst("span")!!.attr("data-email-reader-neutral"))
            assertEquals("Exactly the accepted inline canvas needs a reader gutter", listOf(body.body()), body.select("[$marker]"))
            assertEquals("background:#fff;color:#222$expectedInline", body.body().attr("style"))
        }
    }

    @Test
    fun simpleNeutralPaperKeepsAuthoredPaddingAndBackgroundImages() {
        val meta = "<meta name='color-scheme' content='light dark'>"
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val marker = "data-email-reader-prose"
        val pad = ".paper{background:#fff;color:#222;padding:8px 12px}"
        val image = ".paper{background:#fff url(https://example.invalid/matte.png);color:#222}"
        for (css in listOf(pad, image)) {
            val source = "<head>$meta<style>$css</style></head><body><div class='paper'>Text</div></body>"
            val paper = org.jsoup.Jsoup.parse(processor.processForDisplay(source))
            assertEquals(css, paper.selectFirst("style")!!.data())
            assertTrue(paper.select("[$marker]").isEmpty())
            assertEquals(if (css == pad) "backdrop" else "", paper.selectFirst(".paper")!!.attr("data-email-reader-neutral"))
        }
        val style = "background:#fff;color:#222;padding-right:9px"
        val inline = "<head>$meta</head><body style='$style'>Plain <span style='color:#0000ff'>accent</span></body>"
        val body = org.jsoup.Jsoup.parse(processor.processForDisplay(inline)).body()
        assertEquals("canvas", body.attr("data-email-reader-neutral"))
        assertEquals(style, body.attr("style"))
        assertEquals("left", body.attr("data-email-reader-text-edge"))
        assertFalse(body.hasAttr(marker))
    }

    @Test
    fun simplePaperFallbackPreservesDarkMediaCardsAndImageMattes() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val meta = "<meta name='color-scheme' content='light dark'>"
        val rule = ".paper{background:#fff;color:#000}"
        val wrapper = "<div class='paper'>Plain words</div>"
        val img = "<img src='cid:fixture-logo' alt='Company'>"
        fun clean(head: String, body: String) =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<html><head>$head</head>$body</html>"))
        val controls = listOf(
            clean("$meta<style>$rule @media(prefers-color-scheme:dark){.paper{background:#123;color:white}}</style>", wrapper),
            clean("$meta<style media='screen'>$rule</style>", wrapper),
            clean("$meta<style>$rule</style>", wrapper.replace("Plain words", "Plain words $img")),
            clean("$meta<style>$rule</style>", wrapper.replace("Plain words", "<span style='background:#086;color:#fff'>Card</span>")),
            clean("<style>$rule</style>", wrapper),
            clean("$meta<style>$rule</style>", wrapper.replace("Plain words", "<br>".repeat(65) + "Plain words")),
        )
        for (document in controls) assertTrue(document.select("[data-email-reader-neutral]").isEmpty())
        assertEquals("cid:fixture-logo", controls[2].selectFirst("img")!!.attr("src"))
        assertEquals("background:#086;color:#fff", controls[3].selectFirst("span")!!.attr("style"))
    }

    @Test
    fun `nested image matte keeps its enclosing paper and linked alt ink`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val html = """
            <body>
              <div id="before" style="background:#fff">First notice</div>
              <div id="receipt" style="background:#fff;color:#222">
                <p>Receipt details</p>
                <table><tr><td id="matte" bgcolor="#fff">
                  <a id="logoLink" href="https://example.invalid/" style="color:#13579b">
                    <img src="cid:logo" alt="Company name">
                  </a>
                </td></tr></table>
              </div>
              <div id="after" style="background:#fff">Second notice</div>
            </body>
        """.trimIndent()
        val doc = org.jsoup.Jsoup.parse(processor.processForDisplay(html))
        val marked = doc.select("[data-email-reader-neutral]")
        assertEquals(listOf("before", "after"), marked.map { it.id() })
        assertEquals("#fff", doc.getElementById("matte")!!.attr("bgcolor"))
        assertEquals("color:#13579b", doc.getElementById("logoLink")!!.attr("style"))
        assertEquals("cid:logo", doc.selectFirst("img")!!.attr("src"))
    }

    @Test
    fun `inherit sender ink above a panel and restore eligibility for siblings`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val html = """
            <body><div style="color:#084788">
                <div id="brand" style="background:#fff">Brand text</div>
              </div>
              <a href="https://example.invalid/"><span><div style="background:#fff">Linked text</div></span></a>
              <div id="plain" style="background:#fff">Receipt details</div>
            </body>
        """.trimIndent()
        val doc = org.jsoup.Jsoup.parse(processor.processForDisplay(html))
        assertEquals(listOf("plain"), doc.select("[data-email-reader-neutral]").map { it.id() })
        assertEquals("color:#084788", doc.getElementById("brand")!!.parent()!!.attr("style"))
    }

    @Test
    fun emptySiblingStylePreservesNeutralPaintAndAuthoredSpacing() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val paint = "body { background-color:white; color:#222; }"
        val sheet = "<style>$paint</style>"
        val marker = "data-email-reader-neutral"
        fun render(head: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(
            "<!doctype html><html><head><meta name='color-scheme' content='light dark'>$head</head>" +
                "<body marginwidth='7'><p style='padding:12px 20px'>Receipt</p></body></html>",
        ))

        val single = render(sheet)
        assertEquals("canvas", single.body().attr(marker))
        for (unproven in listOf("<style media='print'></style>", "<style>/*comment*/</style>",
            "<style>p { color: red }</style>", "<style></style>".repeat(16))) {
            assertFalse(render(sheet + unproven).body().hasAttr(marker))
        }
        for (empty in listOf("", "  ", "\u000c\t")) {
            val peer = "<style>$empty</style>"
            for ((head, styleOrder) in listOf(sheet + peer to listOf(paint, empty), peer + sheet to listOf(empty, paint))) {
                val doc = render(head)
                assertEquals("An empty sibling style must preserve the proven neutral canvas",
                    "canvas", doc.body().attr(marker))
                assertEquals("7", doc.body().attr("marginwidth"))
                assertEquals("padding:12px 20px", doc.selectFirst("p")!!.attr("style"))
                assertFalse(doc.body().hasAttr("data-email-reader-prose"))
                assertEquals(styleOrder, doc.head().select("style").take(2).map { it.data() })
            }
        }
    }

    @Test
    fun `unconditional neutral body stylesheets expose the canvas and preserve sender layout`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val css = "body { background-color:white; color:#222; }"
        fun source(head: String, body: String) =
            "<!doctype html><html><head><meta name='color-scheme' content='light dark'>$head</head>$body</html>"

        val html = source("<style>$css</style>", "<body marginwidth='7'><p style='padding:12px 20px'>Receipt</p></body>")
        val doc = org.jsoup.Jsoup.parse(processor.processForDisplay(html))
        val marker = "data-email-reader-neutral"
        assertEquals("canvas", doc.body().attr(marker))
        assertEquals("7", doc.body().attr("marginwidth"))
        assertFalse(doc.body().hasAttr("data-email-reader-prose"))
        assertEquals("padding:12px 20px", doc.selectFirst("p")!!.attr("style"))
        assertEquals(css, doc.selectFirst("style")!!.data())
        assertTrue(org.jsoup.Jsoup.parse(HtmlProcessor(emptySet(), base).processForDisplay(html)).select("[$marker]").isEmpty())
        assertTrue(org.jsoup.Jsoup.parse(processor.processGeneratedContentForDisplay(html)).select("[$marker]").isEmpty())

        val reset = source("<style>body{background:#fafafa}</style><style>body{padding:0;color:black}</style>",
            "<body><p>Text</p></body>")
        val prose = org.jsoup.Jsoup.parse(processor.processForDisplay(reset)).body()
        assertEquals("canvas", prose.attr(marker))
        assertTrue(prose.hasAttr("data-email-reader-prose"))
        assertEquals("padding-inline: var(--smallthings-email-reader-prose-gutter, 0px)", prose.attr("style"))
    }

    @Test
    fun `retain body paint for media rules unsupported selectors authored ink and image mattes`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val canvas = "body{background:#fff;color:#222}"
        val marker = "[data-email-reader-neutral]"
        fun roles(head: String, content: String = "<body>Receipt</body>") =
            org.jsoup.Jsoup.parse(processor.processForDisplay("<head>$head</head>$content")).select(marker)
        for (sheets in listOf(
            "<style>$canvas @media(prefers-color-scheme:dark){body{background:#141414;color:#fff}}</style>",
            "<style>$canvas</style><style media='(prefers-color-scheme:dark)'>body{color:#111}</style>",
            "<style>$canvas p{color:#333}</style>",
            "<style>$canvas body{color:#083375}</style>",
            "<style>body{background:linear-gradient(white,black)}</style>",
            "<style>body{color:#222}</style>",
            "<style>$canvas</style>".repeat(17),
        )) assertTrue(sheets, roles(sheets).isEmpty())
        for (body in listOf(
            "<body style='color:#084788'>Logo caption</body>",
            "<body style='background:linear-gradient(white,black)'>Card</body>",
            "<body><p>Receipt</p><div style='background:white'><img src='cid:logo'></div></body>",
        )) assertTrue(body, roles("<style>$canvas</style>", body).isEmpty())
    }

    @Test
    fun `unpainted tables keep their reader ink inside a converted paper in quirks mode`() {
        val html = """
            <body text="#222"><div id="paper" style="background:#fff">
              <table id="invoice"><tr><td>Invoice details</td></tr></table>
              <div style="background:#153657;color:#fff"><table id="brand"><tr><td>Brand</td></tr></table></div>
            </div></body>
        """.trimIndent()
        val doc = org.jsoup.Jsoup.parse(HtmlProcessor(emptySet(), withPrefix).processForDisplay(html))
        val marker = "data-email-reader-neutral"
        assertEquals("paper", doc.getElementById("paper")!!.attr(marker))
        assertEquals("ink", doc.getElementById("invoice")!!.attr(marker))
        assertFalse(doc.getElementById("brand")!!.hasAttr(marker))
    }

    @Test
    fun `transparent unpainted wrapper preserves the enclosed neutral table proof`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val table = "<table width='100%' bgcolor='#fff'><tr><td style='background:#fff;color:#222;padding:8px 12px'>Receipt</td></tr></table>"
        val marker = "data-email-reader-neutral"
        for (style in listOf("", "background-color:transparent", "background: transparent", "\tBaCkGrOuNd-CoLoR: TrAnSpArEnT ; ")) {
            val doc = org.jsoup.Jsoup.parse(processor.processForDisplay("<div style='$style'>$table</div>"))
            assertEquals(style, "backdrop", doc.selectFirst("table")!!.attr(marker))
            assertEquals(style, "backdrop", doc.selectFirst("td")!!.attr(marker))
            assertEquals("background:#fff;color:#222;padding:8px 12px", doc.selectFirst("td")!!.attr("style"))
            assertTrue(doc.select("[data-email-reader-prose]").isEmpty())
        }
        val authored = org.jsoup.Jsoup.parse(processor.processForDisplay(
            "<div style='background:#345;color:#fff'><div style='background:transparent'>$table</div></div>",
        ))
        assertTrue(authored.select("[$marker=backdrop]").isEmpty())
    }

    @Test
    fun `ordinary flow paper shares the reader backdrop through wrappers tables and cells`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val source = """
            <body><div id="wrapper" style="background:white">
              <table id="sheet" width="100%" bgcolor="#fafafa" cellspacing="0">
                <tr><td id="cell" style="padding:8px 12px;background:#fff;color:#222">
                  Order <a href="https://example.invalid/">details</a>
                </td></tr>
              </table>
            </div></body>
        """.trimIndent()
        for (head in listOf(
            "", "<style>body{padding:0}</style>", "<style>body{background:white;color:black}</style>",
            "<style></style>", "<style>   </style>",
        )) {
            val doc = org.jsoup.Jsoup.parse(processor.processForDisplay("<head>$head</head>$source"))
            val marker = "data-email-reader-neutral"
            for (id in listOf("wrapper", "sheet", "cell")) {
                assertEquals("Backdrop for $id with head [$head]", "backdrop", doc.getElementById(id)!!.attr(marker))
            }
            assertTrue(doc.select("[data-email-reader-prose]").isEmpty())
            assertEquals("100%", doc.getElementById("sheet")!!.attr("width"))
            assertEquals("link", doc.selectFirst("a")!!.attr(marker))
            assertEquals("padding:8px 12px;background:#fff;color:#222", doc.getElementById("cell")!!.attr("style"))
        }
    }

    @Test
    fun `mixed or unproven transparent wrappers do not expose table backdrops`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val table = "<table bgcolor='#fff'><tr><td style='background:#fff;color:#222'>Receipt</td></tr></table>"
        for (wrapper in listOf(
            "<div style='background:#345;background-color:transparent'>",
            "<div style='background-color:transparent;background:#345'>",
            "<div style='background-color:transparent;padding:0'>",
            "<div style='background:linear-gradient(white,transparent)'>",
            "<div style='background:var(--surface)'>",
            "<div style='background:transparent !important'>",
            "<div style='background-color:\u00a0transparent'>",
            "<div style='background:tran\u017fparent'>",
            "<div style='color:#345;background:transparent'>",
        )) {
            val doc = org.jsoup.Jsoup.parse(processor.processForDisplay("$wrapper$table</div>"))
            assertTrue(wrapper, doc.select("[data-email-reader-neutral=backdrop]").isEmpty())
        }
    }

    @Test
    fun `overlaps unknown backing layers and image mattes keep paper opaque`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val card = "<div id='card' style='background:#fff;color:#222'>Receipt</div>"
        val marker = "data-email-reader-neutral"
        for ((head, neighbor) in listOf(
            "<style>div{margin-top:-12px}</style>" to "",
            "" to "<div style='margin-top:-12px'>Previous line</div>",
            "" to "<div style='height:0'>Overflowing text</div>",
            "" to "<div style='display:table-column'>Column</div>",
            "" to "<table align='left'><tr><td>Float</td></tr></table>",
            "" to "<table><tr><td rowspan='2'>Spanning cell</td></tr></table>",
            "" to "<div style='background:#135;color:#fff'><p style='position:absolute'>Independent layer</p></div>",
            "" to "<div style='background:white'><img src='cid:logo'></div>",
        )) {
            val doc = org.jsoup.Jsoup.parse(processor.processForDisplay("<head>$head</head><body>$neighbor$card</body>"))
            assertEquals("$head $neighbor", "paper", doc.getElementById("card")!!.attr(marker))
            assertTrue(doc.select("[$marker=backdrop]").isEmpty())
        }
    }

    @Test
    fun `keep authored dark rules image papers and incomplete proofs authoritative`() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val panel = "<div style='background:white;color:black'>Dispatch details</div>"
        val image = "<div style='background:white'><img src='cid:logo'></div>"
        val media = "<style>@media(prefers-color-scheme:dark){body{background:#123;color:white}}</style>"
        val marker = "data-email-reader-neutral"
        fun marked(source: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(source)).select("[$marker]")
        assertEquals(1, marked("<body>$panel$image</body>").size)
        assertEquals("canvas", marked("<body bgcolor='white' text='#222'>Dispatch details</body>").single().attr(marker))
        assertTrue(marked("<head>$media</head><body>$panel</body>").isEmpty())
        assertTrue(marked("<body style='background:linear-gradient(white, black)'>$panel</body>").isEmpty())
        assertTrue(marked("<body><div style='background:#fff;color:orange'>Warm accent</div></body>").isEmpty())
        assertTrue(marked("<body>$panel${"<br>".repeat(512)}</body>").isEmpty())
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
    fun `plain standalone images leave reader gutters on adjacent text blocks only`() {
        val image = "<img src='https://reader-action.invalid/sentinel.png' width='320' alt=''>"
        val text = "<p>Blocked external image body marker</p>"
        val marker = "data-email-reader-prose"
        val processor = HtmlProcessor(emptySet(), withPrefix)
        fun document(source: String) = org.jsoup.Jsoup.parse(processor.processForDisplay(source))
        val unsized = document("<html><body>$text<img src='https://reader-action.invalid/sentinel.png' alt=''></body></html>")
        val originalImage = unsized.select("img").single()
        assertEquals(listOf("p"), unsized.select("[$marker]").map { it.normalName() })
        assertEquals("https://reader-action.invalid/sentinel.png", originalImage.attr("src"))
        assertTrue(originalImage.hasAttr("alt") && originalImage.attr("alt").isEmpty())
        assertFalse(originalImage.hasAttr("width") || originalImage.hasAttr("height") || originalImage.hasAttr(marker))
        val doc = document("<body>$text$image<h2 dir='rtl'><strong>More</strong></h2></body>")
        assertEquals(listOf("p", "h2"), doc.select("[$marker]").map { it.normalName() })
        assertEquals("320", doc.selectFirst("img")!!.attr("width"))
        assertEquals("https://reader-action.invalid/sentinel.png", doc.selectFirst("img")!!.attr("src"))
        assertTrue(document("<p style='padding:0'>Text</p>$image").selectFirst("p")!!.attr("style")
            .contains("var(--smallthings-email-reader-prose-gutter, 0px)"))
        val reset = document("<head><style>body { margin:0; padding:0 }</style></head>$text$image")
        assertEquals(listOf("p"), reset.select("[$marker]").map { it.normalName() })
        assertTrue(document(image).select("[$marker]").isEmpty())
        for (source in listOf(
            "<style>p{margin:0}</style>$text$image", "<body leftmargin='5'>$text$image</body>",
            "<body style='background:#abc'>$text$image</body>", "<p style='padding:2px'>Text</p>$image",
            "$text<table><tr><td>$image</td></tr></table>", "$text<div style='background:#34b'>Card</div>$image",
            "$text<img src='cid:logo' align='left'>", "$text<p>Text $image</p>", "$text$image bare text",
            "$text$image" + "<p>Text</p>".repeat(260),
        )) {
            assertTrue(source.take(80), document(source).select("[$marker]").isEmpty())
        }
        val ordinary = HtmlProcessor(emptySet(), base).processForDisplay("$text$image")
        val generated = processor.processGeneratedContentForDisplay("$text$image")
        assertFalse(ordinary.contains(marker))
        assertFalse(generated.contains(marker))
    }

    @Test
    fun preformattedTextBesideAStandaloneImageGetsItsOwnGutter() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        val image = "<img src='cid:banner' width='100%' height='8'>"
        val sample = "ימין\n  קוד"
        fun document(style: String = "") = org.jsoup.Jsoup.parse(processor.processForDisplay(
            "$image<pre dir='rtl'$style><code>$sample</code></pre>",
        ))
        val markers = "[data-email-reader-prose], [data-email-reader-text-edge]"
        val result = document()
        assertEquals(listOf("pre"), result.select(markers).map { it.normalName() })
        assertEquals(sample, result.selectFirst("pre > code")!!.wholeText())
        assertEquals("rtl", result.selectFirst("pre")!!.attr("dir"))
        assertEquals("100%", result.selectFirst("img")!!.attr("width"))
        assertEquals("cid:banner", result.selectFirst("img")!!.attr("src"))

        val inset = document(" style='padding-inline:24px'")
        assertTrue(inset.select(markers).isEmpty())
        assertEquals("padding-inline:24px", inset.selectFirst("pre")!!.attr("style"))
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
    fun pairedRgbBodyPaintKeepsTheSameReaderCanvasAndGutterAsHex() {
        val processor = HtmlProcessor(emptySet(), withPrefix)
        fun clean(light: String, dark: String, content: String = "<p>Delivery update</p>") =
            org.jsoup.Jsoup.parse(processor.processForDisplay(
                "<head><style>body{background:$light;color:black;padding:0}" +
                    "@media(prefers-color-scheme:dark){body{background:$dark;color:white}}</style></head>" +
                    "<body>$content</body>",
            )).body()

        val canvas = "data-email-reader-prose-canvas"
        val gutter = "data-email-reader-prose"
        val hex = clean("#fafafa", "#141414")
        assertTrue(hex.hasAttr(canvas) && hex.hasAttr(gutter))
        for (unsupported in listOf("rgb(300,20,20)", "rgb(20,\u000b20,20)", "rgb(٢٠,20,20)", "\u00a0rgb(20,20,20)",
            "rgba(20,20,20,0.5)", "linear-gradient(white,black)")) {
            assertFalse(clean("#fafafa", unsupported).hasAttr(canvas))
        }
        assertFalse(clean("rgb(250,250,250)", "rgb(20,20,20)", "<table><tr><td>Card</td></tr></table>").hasAttr(canvas))
        val rgb = clean("rgb(250, 250, 250)", "rgb(20, 20, 20)")
        assertTrue("Equivalent RGB paper must expose native grain in both schemes", rgb.hasAttr(canvas))
        assertTrue(rgb.hasAttr(gutter))
        assertEquals(hex.attr("style"), rgb.attr("style"))
    }

    @Test
    fun `paired body paint opts only simple prose into the native reader canvas`() {
        val processor = HtmlProcessor(setOf("reader"), withPrefix)
        val marker = "data-email-reader-prose-canvas"
        val base = "body { color: #202124 } .newsletter body { background: #fafafa }"
        val dark = "@media(prefers-color-scheme:dark) { .newsletter body {background: #213344; color: #f1f6fa} }"
        val light = "@media(prefers-color-scheme:light) { body {background-color:white; color:black} }"
        val text = "<p>Delivery update</p><p style='text-align:right'>Dispatch confirmation</p>"
        fun clean(css: String, content: String = text) = org.jsoup.Jsoup.parse(processor.processForDisplay(
            "<html class='newsletter'><head><style>$css</style></head><body>$content</body></html>",
        ))
        for (css in listOf(base, "$base $dark", "$base $light $dark")) {
            val doc = clean(css)
            assertTrue(doc.body().hasAttr(marker))
            assertEquals(listOf(doc.body()), doc.select("[$marker]").toList())
            assertEquals(css, doc.selectFirst("style")?.data())
        }
        for (css in listOf(dark, "$base body {color:black}", "$base $dark".replace("; color: #f1f6fa", ""),
            "$base @media(prefers-color-scheme:light) { body { margin:0 } }", "$base .newsletter p { color:red }")) {
            assertFalse(clean(css).body().hasAttr(marker))
        }
        assertFalse(clean("$base $dark", "<p>   </p>").body().hasAttr(marker))
        val card = "<div style='background:#213344;color:#f1f6fa'><p>Order details</p></div>"
        for (content in listOf(card, "<p style='color:#223344'>Ink</p>", "<img src='cid:logo'>", "<a href='https://example.invalid'>Link</a>", "<p>Mail</p>".repeat(256))) {
            assertFalse(clean("$base $dark", text + content).body().hasAttr(marker))
        }
        assertEquals("background:#213344;color:#f1f6fa", clean("$base $dark", text + card).selectFirst("div")?.attr("style"))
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
        val equivalentRgb = css.replace("color: #202124", "color: rgb(32,33,36)")
        val rgbResult = parse(equivalentRgb)
        assertEquals(result.body().attributes(), rgbResult.body().attributes())
        assertEquals(equivalentRgb, rgbResult.selectFirst("style")?.data())
        assertFalse(result.select("[data-email-reader-ink], [data-email-reader-white-paper]").isNotEmpty())
        for (stylesheet in listOf(
            css + "body { padding: 3px }",
            css.replace(".newsletter", ".newsletter-other"),
            css.replace(".newsletter body", ".newsletter > body"),
            css.replace("prefers-color-scheme:dark", "min-width:480px"),
            css.replace("prefers-color-scheme:dark", "prefers-color-scheme:dark) and (min-width:480px"),
            css.replace("color: #202124", "color: rgb(32,33,256)"),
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
    fun `ordinary sender HTML gets only the two reader roles and no generated head prefix`() {
        val source = "<html><head><style>body {background: white}</style></head>" +
            "<body><div style=\"background: white\">No authored foreground</div></body></html>"
        val expected = HtmlProcessor(emptySet(), base).processForDisplay(source)
        val actual = HtmlProcessor(emptySet(), withPrefix).processForDisplay(source)
        assertFalse(actual.contains(prefix))

        val marker = "data-email-reader-neutral"
        val document = org.jsoup.Jsoup.parse(actual)
        val marked = document.select("[$marker]")
        assertEquals(listOf("body" to "canvas", "div" to "backdrop"), marked.map { it.normalName() to it.attr(marker) })
        marked.removeAttr(marker)
        val gutter = document.select("[data-email-reader-text-edge]")
        assertEquals(listOf("div" to "both"), gutter.map { it.normalName() to it.attr("data-email-reader-text-edge") })
        gutter.removeAttr("data-email-reader-text-edge")
        document.outputSettings().prettyPrint(false)
        assertEquals(expected, document.outerHtml())
    }

}
