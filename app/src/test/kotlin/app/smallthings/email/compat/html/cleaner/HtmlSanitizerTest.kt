package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlSanitizerTest {
    private val htmlSanitizer = HtmlSanitizer

    // The app consumes the compact shell directly. Use a DOM only for test assertions.
    private fun HtmlSanitizer.sanitize(html: String): Document =
        Jsoup.parse(display(html, false, HtmlDisplayPolicy("", null, emptyList())))

    @Test
    fun displayHtmlPreservesImageAndTableLayout() {
        val head = object : HtmlHeadPrefixProvider {
            override val headPrefixHtml = "<!--generated-->"
            override val headHtml = "<style>p { color:inherit }</style>"
        }
        val authored = """<table width='100%'><tr><td style='padding:0 25px'>
            <img src='https://example.test/one' srcset='https://example.test/other 2x' width=180>
            <img src='https://example.test/two'></td></tr></table>"""
        val sanitized = HtmlProcessor(emptySet(), head).processForDisplay(authored)
        val body = Jsoup.parse(sanitized).body()
        assertEquals("100%", body.selectFirst("table")!!.attr("width"))
        assertEquals("padding:0 25px", body.selectFirst("td")!!.attr("style"))
        assertEquals("180", body.selectFirst("img")!!.attr("width"))
        assertEquals(listOf("https://example.test/one", "https://example.test/two"), body.select("img").eachAttr("src"))
    }

    @Test
    fun shippingSanitizerRetainsCssBackgroundsAndSvgImageUrlsAndDropsSrcsetAndInlineSvg() {
        val head = object : HtmlHeadPrefixProvider {
            override val headPrefixHtml = "<!--generated-->"
            override val headHtml = ""
        }
        val source = """<head><style>.masthead{background-image:url(https://example.test/head.png)}</style></head>
            <body><table background="https://example.test/table.png"><tr><td class="masthead"
            style="background-image:url(https://example.test/cell.png)">
            <img src="https://example.test/photo.png" srcset="https://example.test/photo2.png 2x">
            <img src="https://example.test/vector.svg"><img src="http://example.test/clear.png">
            <svg><image href="https://example.test/vector-photo.png"></image></svg></td></tr></table></body>"""
        val sanitized = HtmlProcessor(emptySet(), head).processForDisplay(source)
        val doc = Jsoup.parse(sanitized)
        assertEquals(".masthead{background-image:url(https://example.test/head.png)}", doc.selectFirst("style")!!.data())
        assertEquals("https://example.test/table.png", doc.selectFirst("table")!!.attr("background"))
        assertEquals("background-image:url(https://example.test/cell.png)", doc.selectFirst("td")!!.attr("style"))
        assertEquals(listOf("https://example.test/photo.png", "https://example.test/vector.svg", "http://example.test/clear.png"),
            doc.select("img").eachAttr("src"))
        assertEquals(0, doc.select("[srcset], svg, image").size)
    }

    @Test
    fun readerInkFollowsSolidAuthorPaintAndRespectsInheritedForeground() {
        val document = htmlSanitizer.sanitize(
            """<body><table bgcolor="#fff"><tr><td id="dark" style="background-color: #202020">Text</td>
                <td id="paired" style="background:white;color:navy">Text</td></tr></table>
                <div style="color:green"><div id="inherited" style="background:#eee">Text</div></div>
                <div id="transparent" style="background: transparent">Text</div>
                <p id="forged" data-email-reader-ink="white">Text</p></body>""",
        )
        assertThat(document.select("[data-email-reader-ink]").map { it.tagName() to it.attr("data-email-reader-ink") })
            .isEqualTo(listOf("table" to "black", "td" to "white"))
    }

    @Test
    fun readerInkPreservesStylesheetCascadeAndLegacyBodyText() {
        for (source in listOf(
            """<style>body {color: navy}</style><body bgcolor="white">Message</body>""",
            """<body bgcolor="white" text="navy"><div style="background:black">Message</div></body>""",
        )) {
            assertThat(htmlSanitizer.sanitize(source).select("[data-email-reader-ink]").size).isEqualTo(0)
        }
    }

    @Test
    fun readerAddsImplicitInkWhenAuthorStylesOnlySetLayout() {
        val source = """
            <html><head><meta name="color-scheme" content="light dark">
                <style>.unrelated { margin: 0 } #wrapper { padding: 0 1em; }</style>
            </head><body>
                <table><tr><td id="implicit" bgcolor="#ffffff" style="background-color:#ffffff">Implicit</td>
                <td id="explicit" style="background-color:#253749;color:#ffffff">Explicit</td></tr></table>
                <div style="color: navy"><div id="inherited" style="background-color:white">Inherited</div></div>
            </body></html>
        """.trimIndent()
        val document = htmlSanitizer.sanitize(source)
        assertThat(document.select("[data-email-reader-ink]").map { it.id() to it.attr("data-email-reader-ink") })
            .isEqualTo(listOf("implicit" to "black"))
        assertThat(document.selectFirst("style")?.data())
            .isEqualTo(".unrelated { margin: 0 } #wrapper { padding: 0 1em; }")
        assertThat(document.selectFirst("meta[name=color-scheme]")?.attr("content")).isEqualTo("light dark")
        assertThat(document.selectFirst("#explicit")?.attr("style")).isEqualTo("background-color:#253749;color:#ffffff")
        assertThat(document.selectFirst("#inherited")?.parent()?.attr("style")).isEqualTo("color: navy")
    }

    @Test
    fun readerLeavesInkAndBackgroundOwnershipWithStylesheetsThatCanPaint() {
        for (stylesheet in listOf(
            ".unrelated { margin: 0 } body { color: navy }",
            "td { background-color: #fff; padding: 2px }",
            "td { -webkit-text-fill-color: purple }",
            "@media (prefers-color-scheme: dark) { body { color: white } }",
            "@import 'owned-test.css'; .unrelated { margin: 0 }",
            ".unrelated { margin: var(--spacing); }",
        )) {
            val document = htmlSanitizer.sanitize(
                """<style>$stylesheet</style><body><div style="background-color:white">Message</div></body>""",
            )
            assertThat(document.select("[data-email-reader-ink]").size).isEqualTo(0)
            assertThat(document.selectFirst("style")?.data()).isEqualTo(stylesheet)
        }
    }

    @Test
    fun readerCapsTheTotalLayoutStylesheetWork() {
        val body = """<body><div style="background-color:white">Message</div></body>"""
        val layout = ".unrelated { margin: 0 }"
        val oneWithinBudget = "<style>" + layout.repeat(200) + "</style>"
        val tooMany = "<style>$layout</style>".repeat(17)
        val blank = "<style>  </style>"
        assertThat(htmlSanitizer.sanitize(blank + body).select("[data-email-reader-ink]").size).isEqualTo(1)
        assertThat(htmlSanitizer.sanitize(oneWithinBudget + body).select("[data-email-reader-ink]").size).isEqualTo(1)
        assertThat(htmlSanitizer.sanitize(oneWithinBudget.repeat(2) + body).select("[data-email-reader-ink]").size).isEqualTo(0)
        assertThat(htmlSanitizer.sanitize(tooMany + body).select("[data-email-reader-ink]").size).isEqualTo(0)
    }

    @Test
    fun readerMarksOnlyProvenPlainWhitePaperInDarkAwareMail() {
        val source = """
            <html><head><meta name="color-scheme" content="light dark"><style>.unrelated { margin: 0 }</style></head>
            <body><table width="100%" cellpadding="8" cellspacing="0" border="0"><tr>
                <td id="paper" bgcolor="#ffffff" style="background-color: #fff"><b>Implicit sample</b></td>
                <td id="navy" bgcolor="#253749" style="background-color:#253749;color:#fff">Explicit</td>
                <td id="descendant" bgcolor="white"><span style="color:black">Sender ink</span></td>
                <td id="link" bgcolor="white"><a href="https://example.invalid/">Sender link</a></td>
                <td id="image" bgcolor="white"><img src="cid:logo">Logo</td>
                <td id="force" style="background-color:#fff !important">Explicit priority</td>
                <td id="other-paint" style="background:#fff; box-shadow:0 0 #fff">Other paint</td>
                <td id="forged" data-email-reader-white-paper>Sender marker</td>
                <td id="swatch" bgcolor="#fff"><b> &nbsp; </b></td>
            </tr></table>
            <table bgcolor="#123"><tr><td id="painted-parent" bgcolor="#fff">Sender surface</td></tr></table>
            <table background="cid:paper"><tr><td id="image-parent" bgcolor="#fff">Sender image surface</td></tr></table>
            <div style="color:navy"><table><tr><td id="ink-parent" bgcolor="#fff">Inherited</td></tr></table></div>
            </body></html>
        """.trimIndent()
        val document = htmlSanitizer.sanitize(source)
        assertThat(document.select("[data-email-reader-white-paper]").map { it.id() }).isEqualTo(listOf("paper"))
        assertThat(document.selectFirst("#paper")?.attr("style")).isEqualTo("background-color: #fff")
        assertThat(document.selectFirst("#navy")?.attr("style")).isEqualTo("background-color:#253749;color:#fff")
        assertThat(document.selectFirst("#descendant")?.attr("data-email-reader-ink")).isEqualTo("black")
    }

    @Test
    fun readerDeclinesWhitePaperWithoutCompleteAuthorAndTraversalProof() {
        val scheme = """<meta name="color-scheme" content="light dark">"""
        val cell = """<table><tr><td bgcolor="#fff">Paper</td></tr></table>"""
        val sources = listOf(
            cell,
            scheme + scheme + cell,
            """<meta name="color-scheme" content="light dark" media="(prefers-color-scheme: light)">""" + cell,
            scheme + cell + """<table><tr><td bgcolor="#fff">${" ".repeat(8_193)}</td></tr></table>""",
            scheme + "<style>body { color: navy }</style>" + cell,
            """<html style="color: black"><head>$scheme</head><body>$cell</body></html>""",
            scheme + cell + "<div></div>".repeat(2_050),
        )
        for (source in sources) {
            assertThat(htmlSanitizer.sanitize(source).select("[data-email-reader-white-paper]").size).isEqualTo(0)
        }
    }

    @Test
    fun readerWithoutStylesheetsPreservesLegacyPaintAndStripsUntrustedAttributes() {
        val source = """
            <body bgcolor="#fff" onclick="ignored">
                <table bgcolor="#000" style=""><tbody><tr><td>Dark</td></tr></tbody></table>
                <a href="https://example.com"><span style="background:#000">Link</span></a>
                <p data-email-reader-ink="white">Text</p><script>ignored</script>
            </body>
        """.compactHtml()

        assertThat(htmlSanitizer.sanitize(source).toCompactString()).isEqualTo(
            """
            <html><head></head><body bgcolor="#fff" data-email-reader-ink="black">
                <table bgcolor="#000" style="" data-email-reader-ink="white"><tbody><tr><td>Dark</td></tr></tbody></table>
                <a href="https://example.com"><span style="background:#000">Link</span></a>
                <p>Text</p>
            </body></html>
            """.compactHtml(),
        )
    }

    @Test
    fun shouldRemoveMetaRefreshInHead() {
        val html =
            """
            <html>
            <head><meta http-equiv="refresh" content="1; URL=http://example.com/"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshBetweenHeadAndBody() {
        val html =
            """
            <html>
            <head></head>
            <meta http-equiv="refresh" content="1; URL=http://example.com/">
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshInBody() {
        val html =
            """
            <html>
            <head></head>
            <body><meta http-equiv="refresh" content="1; URL=http://example.com/">Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshWithUpperCaseAttributeValue() {
        val html =
            """
            <html>
            <head><meta http-equiv="REFRESH" content="1; URL=http://example.com/"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshWithMixedCaseAttributeValue() {
        val html =
            """
            <html>
            <head><meta http-equiv="Refresh" content="1; URL=http://example.com/"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshWithoutQuotesAroundAttributeValue() {
        val html =
            """
            <html>
            <head><meta http-equiv=refresh content="1; URL=http://example.com/"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshWithSpacesInAttributeValue() {
        val html =
            """
            <html>
            <head><meta http-equiv="refresh " content="1; URL=http://example.com/"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMultipleMetaRefreshTags() {
        val html =
            """
            <html>
            <head><meta http-equiv="refresh" content="1; URL=http://example.com/"></head>
            <body><meta http-equiv="refresh" content="1; URL=http://example.com/">Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>Message</body></html>")
    }

    @Test
    fun shouldRemoveMetaRefreshButKeepOtherMetaTags() {
        val html =
            """
            <html>
            <head>
            <meta http-equiv="content-type" content="text/html; charset=UTF-8">
            <meta http-equiv="refresh" content="1; URL=http://example.com/">
            </head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head><meta http-equiv="content-type" content="text/html; charset=UTF-8"></head>
            <body>Message</body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun shouldProduceValidHtmlFromHtmlWithXmlDeclaration() {
        val html =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html>
            <head></head>
            <body></body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body></body></html>")
    }

    @Test
    fun shouldNormalizeTables() {
        val html = "<html><head></head><body><table><tr><td></td><td></td></tr></table></body></html>"

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            "<html><head></head><body><table><tbody><tr><td></td><td></td></tr></tbody></table></body></html>",
        )
    }

    @Test
    fun shouldHtmlEncodeXmlDirectives() {
        val html =
            """
            <html>
            <head></head>
            <body>
            <table><tr><td><!==><!==>Hmailserver service shutdown:</td><td><!==><!==>Ok</td></tr></table>
            </body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body><table><tbody><tr><td>Hmailserver service shutdown:</td><td>Ok</td></tr></tbody></table></body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun shouldKeepHrTags() {
        val html = "<html><head></head><body>one<hr>two<hr />three</body></html>"

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body>one<hr>two<hr>three</body></html>")
    }

    @Test
    fun shouldKeepInsDelTags() {
        val html = "<html><head></head><body><ins>Inserted</ins><del>Deleted</del></body></html>"

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun shouldKeepMapAreaTags() {
        val html =
            """
            <html>
            <head></head>
            <body>
            <map name="planetmap">
                <area shape="rect" coords="0,0,82,126" href="http://domain.com/sun.htm" alt="Sun">
                <area shape="circle" coords="90,58,3" href="http://domain.com/mercur.htm" alt="Mercury">
                <area shape="circle" coords="124,58,8" href="http://domain.com/venus.htm" alt="Venus">
            </map>
            </body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun shouldKeepImgUsemap() {
        val html =
            """
            <html>
            <head></head>
            <body><img src="http://domain.com/image.jpg" usemap="#planetmap"></body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun shouldKeepAllowedElementsInHeadAndSkipTheRest() {
        val html =
            """
            <html>
            <head>
            <title>remove this</title>
            <style>keep this</style>
            <script>remove this</script>
            </head>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString())
            .isEqualTo("<html><head><style>keep this</style></head><body></body></html>")
    }

    @Test
    fun shouldRemoveIFrames() {
        val html = """<html><body><iframe src="http://www.google.com" /></body></html>"""

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo("<html><head></head><body></body></html>")
    }

    @Test
    fun shouldKeepFormattingTags() {
        val html = """<html><body><center><font face="Arial" color="red" size="12">A</font></center></body></html>"""

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body><center><font face="Arial" color="red" size="12">A</font></center></body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    // Anchor activation belongs to the reader. The display cleaner preserves destinations.
    @Test
    fun shouldKeepUris() {
        val html =
            """
            <html>
            <body>
            <a href="http://example.com/index.html">HTTP</a>
            <a href="https://example.com/default.html">HTTPS</a>
            <a href="mailto:user@example.com">Mailto</a>
            <a href="tel:00442079460111">Telephone</a>
            <a href="sms:00442079460111">SMS</a>
            <a href="sip:user@example.com">SIP</a>
            <a href="unknown:foobar">Unknown</a>
            <a href="rtsp://example.com/media.mp4">RTSP</a>
            </body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            <a href="http://example.com/index.html">HTTP</a>
            <a href="https://example.com/default.html">HTTPS</a>
            <a href="mailto:user@example.com">Mailto</a>
            <a href="tel:00442079460111">Telephone</a>
            <a href="sms:00442079460111">SMS</a>
            <a href="sip:user@example.com">SIP</a>
            <a href="unknown:foobar">Unknown</a>
            <a href="rtsp://example.com/media.mp4">RTSP</a>
            </body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun shouldKeepDirAttribute() {
        val html =
            """
            <html>
            <head></head>
            <body><table><tbody><tr><td dir="rtl"></td></tr></tbody></table></body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun shouldKeepAllowedBodyAttributes() {
        val html =
            """
            <html>
            <body style="color: #fff" onload="alert()" class="body" id></body>
            </html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body style="color: #fff" class="body" id></body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun `should keep HTML 5 doctype`() {
        val html =
            """
            <!doctype html>
            <html><head></head><body>text</body></html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun `should keep HTML 4_01 doctype`() {
        val html =
            """
            <!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
            <html><head></head><body>text</body></html>
            """.trimIndent().trimLineBreaks()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
            <html><head></head><body>text</body></html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun `should keep 'align' attribute on 'div' element`() {
        val html = """<div align="center">text</div>"""

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            <div align="center">text</div>
            </body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun `should keep 'name' attribute on 'a' element`() {
        val html = """<a name="something">"""

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            <a name="something"></a>
            </body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    @Test
    fun `should keep 'tt' element`() {
        assertTagsNotStripped("tt")
    }

    @Test
    fun `should keep 'kbd' element`() {
        assertTagsNotStripped("kbd")
    }

    @Test
    fun `should keep 'samp' element`() {
        assertTagsNotStripped("samp")
    }

    @Test
    fun `should keep 'var' element`() {
        assertTagsNotStripped("var")
    }

    @Test
    fun `should keep 's' element`() {
        assertTagsNotStripped("s")
    }

    @Test
    fun `should keep 'base' element`() {
        val html =
            """
            <html>
              <head>
                <base href="https://domain.example/">
              </head>
              <body>
                <a href="relative">Link</a>
              </body>
            </html>
            """.compactHtml()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun `should keep 'style' element in body`() {
        val html =
            """
            <html>
              <head></head>
              <body>
                <style>.test { color: #000 }</style>
              </body>
            </html>
            """.compactHtml()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(html)
    }

    @Test
    fun `should move style tags out of anchors`() {
        val html =
            """
            <html>
              <head></head>
              <body bgcolor="#fff">
                <a href="https://example.com/">
                  <STYLE>.x{color:#00f}</STYLE>
                  <span>Link text</span>
                </a>
              </body>
            </html>
            """.compactHtml()

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html><head></head><body bgcolor="#fff">
                <style>.x{color:#00f}</style>
                <a href="https://example.com/"><span>Link text</span></a>
            </body></html>
            """.compactHtml(),
        )
    }

    private fun assertTagsNotStripped(element: String) {
        val html = """<$element>some text</$element>"""

        val result = htmlSanitizer.sanitize(html)

        assertThat(result.toCompactString()).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            <$element>some text</$element>
            </body>
            </html>
            """.trimIndent().trimLineBreaks(),
        )
    }

    private fun Document.toCompactString(): String {
        outputSettings()
            .prettyPrint(false)
            .indentAmount(0)

        return html()
    }

    private fun String.trimLineBreaks() = replace("\n", "")

    private fun String.compactHtml() = lines().joinToString(separator = "") { it.trim() }
}
