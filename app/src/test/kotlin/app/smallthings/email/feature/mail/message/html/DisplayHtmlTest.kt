package app.smallthings.email.legacy.message.html

import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.GeneratedMessageCss
import assertk.Assert
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayHtmlTest {
    val displayHtml = DisplayHtml(
        htmlSettings = HtmlSettings(useDarkMode = false),
        cssClassNameProvider = FakeCssClassNameProvider(),
        cssStyleProviders = listOf(),
    )

    @Test
    fun wrapMessageContent_addsViewportMetaElement() {
        val html = displayHtml.wrapMessageContent("Some text")

        assertThat(html).containsHtmlElement("head > meta[name=viewport]")
    }

    @Test
    fun wrapMessageContent_setsDirToAuto() {
        val html = displayHtml.wrapMessageContent("Some text")

        assertThat(html).containsHtmlElement("html[dir=auto]")
    }

    @Test
    fun generatedPlainTextUsesThePlatformSansSerifInBothThemes() {
        val classes = FakeCssClassNameProvider(plainTextMessagePreClassName = "generated-plain")
        val factories = listOf(
            GeneratedMessageCss.Factory(classes),
        )
        for (dark in listOf(false, true)) {
            val display = DisplayHtml(HtmlSettings(useDarkMode = dark), classes, factories)
            val html = display.wrapPlainTextForReader("<pre class='generated-plain'>a  b</pre>")
            val doc = Jsoup.parse(html)
            val styles = doc.select("head > style")
            assertThat(styles).hasSize(1)
            val preRule = styles.single().data().substringAfter('}')
            assertThat(preRule.trim().lines().map { it.trim() }).isEqualTo(
                listOf(
                    "pre.generated-plain {", "white-space: pre-wrap;", "word-wrap: break-word;",
                    "font-family: sans-serif;", "margin-top: 0px;", "}",
                ),
            )
            assertThat(doc.select("body > pre.generated-plain").single().wholeText()).isEqualTo("a  b")
        }
    }

    @Test
    fun wrapMessageContent_putsMessageContentInBody() {
        val content = "Some text"

        val html = displayHtml.wrapMessageContent(content)

        assertThat(html).bodyText().isEqualTo(content)
    }

    @Test
    fun preservesPreformattedPipesAndLineEndings() {
        val fragment = "<pre>table\r\n  | left | right |\n| row | value |</pre>"

        val html = displayHtml.wrapPlainTextForReader(fragment)

        assertThat(html.substringAfter("<pre>").substringBefore("</pre>"))
            .isEqualTo(fragment.removeSurrounding("<pre>", "</pre>"))
    }

    @Test
    fun statusIsLiteralText() {
        val status = "Empty & <img src='example'>"
        assertThat(displayHtml.wrapStatusMessage(status)).bodyText().isEqualTo(status)
    }

    private fun Assert<String>.containsHtmlElement(cssQuery: String) = given { actual ->
        assertThat(actual).htmlElements(cssQuery).hasSize(1)
    }

    private fun Assert<String>.htmlElements(cssQuery: String) = transform { html ->
        Jsoup.parse(html).select(cssQuery)
    }

    private fun Assert<String>.bodyText() = transform { html ->
        Jsoup.parse(html).body().text()
    }

    private class FakeCssClassNameProvider(
        override val defaultNamespaceClassName: String = "mock defaultNamespaceClassName",
        override val rootClassName: String = "mock rootClassName",
        override val mainContentClassName: String = "mock mainContentClassName",
        override val plainTextMessagePreClassName: String = "mock plainTextMessagePreClassName",
        override val signatureClassName: String = "mock signatureClassName",
    ) : CssClassNameProvider
}

class GenericUriParserTest {
    private val parser = UriMatcher

    @Test
    fun `mailto URIs`() {
        // Examples from RFC 6068
        assertUriValid("mailto:chris@example.com")
        assertUriValid("mailto:infobot@example.com?subject=current-issue")
        assertUriValid("mailto:infobot@example.com?body=send%20current-issue")
        assertUriValid("mailto:infobot@example.com?body=send%20current-issue%0D%0Asend%20index")
        assertUriValid("mailto:list@example.org?In-Reply-To=%3C3469A91.D10AF4C@example.com%3E")
        assertUriValid("mailto:majordomo@example.com?body=subscribe%20bamboo-l")
        assertUriValid("mailto:joe@example.com?cc=bob@example.com&body=hello")
        assertUriValid("mailto:gorby%25kremvax@example.com")
        assertUriValid("mailto:unlikely%3Faddress@example.com?blat=foop")
        assertUriValid("mailto:%22not%40me%22@example.org")
        assertUriValid("mailto:%22oh%5C%5Cno%22@example.org")
        assertUriValid("mailto:%22%5C%5C%5C%22it's%5C%20ugly%5C%5C%5C%22%22@example.org")
        assertUriValid("mailto:user@example.org?subject=caf%C3%A9")
        assertUriValid("mailto:user@example.org?subject=%3D%3Futf-8%3FQ%3Fcaf%3DC3%3DA9%3F%3D")
        assertUriValid("mailto:user@example.org?subject=%3D%3Fiso-8859-1%3FQ%3Fcaf%3DE9%3F%3D")
        assertUriValid("mailto:user@example.org?subject=caf%C3%A9&body=caf%C3%A9")
        assertUriValid("mailto:user@%E7%B4%8D%E8%B1%86.example.org?subject=Test&body=NATTO")
    }

    @Test
    fun `XMPP URIs`() {
        // Examples from RFC 5122
        assertUriValid("xmpp:node@example.com")
        assertUriValid("xmpp://guest@example.com")
        assertUriValid("xmpp://guest@example.com/support@example.com?message")
        assertUriValid("xmpp:support@example.com?message")
        assertUriValid("xmpp:example-node@example.com/some-resource")
        assertUriValid("xmpp:example.com")
        assertUriValid("xmpp:example-node@example.com?message")
        assertUriValid("xmpp:example-node@example.com?message;subject=Hello%20World")
        assertUriValid("xmpp:nasty!%23\$%25()*+,-.;=%3F%5B%5C%5D%5E_%60%7B%7C%7D~node@example.com")
        assertUriValid(
            "xmpp:node@example.com/repulsive" +
                "%20!%23%22\$%25&'()*+,-.%2F:;%3C=%3E%3F%40%5B%5C%5D%5E_%60%7B%7C%7D~resource",
        )
        assertUriValid("xmpp:ji%C5%99i@%C4%8Dechy.example/v%20Praze")
    }

    @Test
    fun `matrix URIs`() {
        // Examples from MSC 2312
        assertUriValid("matrix:r/someroom:example.org")
        assertUriValid("matrix:u/me:example.org")
        assertUriValid("matrix:r/someroom:example.org/e/Arbitrary_Event_Id")
        assertUriValid("matrix:u/her:example.org")
        assertUriValid("matrix:u/her:example.org?action=chat")
        assertUriValid("matrix:roomid/rid:example.org")
        assertUriValid("matrix:r/us:example.org")
        assertUriValid("matrix:roomid/rid:example.org?action=join&via=example2.org")
        assertUriValid("matrix:r/us:example.org?action=join")
        assertUriValid("matrix:r/us:example.org/e/lol823y4bcp3qo4")
        assertUriValid("matrix:roomid/rid:example.org/event/lol823y4bcp3qo4?via=example2.org")
    }

    @Test
    fun `negative 'startPos' value`() {
        assertFailure {
            parser.endOfUri("test", -1)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Invalid 'startPos' value")
    }

    @Test
    fun `out of bounds 'startPos' value`() {
        assertFailure {
            parser.endOfUri("test", 4)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Invalid 'startPos' value")
    }

    private fun assertUriValid(input: String) {
        val result = parser.endOfUri(input, 0)

        assertThat(result).isNotNull().isEqualTo(input.length)
    }
}

object HtmlHelper {
    @JvmStatic
    fun extractText(html: String): String {
        return Jsoup.clean(html, Safelist.none())
    }
}

class HttpUriParserTest {
    private val parser = UriMatcher

    @Test
    fun `missing domain`() {
        assertInvalidUri("http://")
    }

    @Test
    fun `missing domain followed by slash`() {
        assertInvalidUri("http:///")
    }

    @Test
    fun `simple domain`() {
        assertValidUri("http://www.google.com")
    }

    @Test
    fun `simple domain with https`() {
        assertValidUri("https://www.google.com")
    }

    @Test
    fun `simple RTSP URI`() {
        assertValidUri("rtsp://example.com/media.mp4")
    }

    @Test
    fun `subdomain starting with invalid character`() {
        assertInvalidUri("http://-www.google.com")
    }

    @Test
    fun `domain with trailing slash`() {
        assertValidUri("http://www.google.com/")
    }

    @Test
    fun `domain with user info`() {
        assertValidUri("http://test@google.com/")
    }

    @Test
    fun `domain with full user info`() {
        assertValidUri("http://test:secret@google.com/")
    }

    @Test
    fun `domain without www`() {
        assertValidUri("http://google.com/")
    }

    @Test
    fun query() {
        assertValidUri("http://google.com/give/me/?q=mode&c=information")
    }

    @Test
    fun fragment() {
        assertValidUri("http://google.com/give/me#only-the-best")
    }

    @Test
    fun `query and fragment`() {
        assertValidUri("http://google.com/give/me/?q=mode&c=information#only-the-best")
    }

    @Test
    fun `IPv4 address`() {
        assertValidUri("http://127.0.0.1")
    }

    @Test
    fun `IPv4 address with trailing slash`() {
        assertValidUri("http://127.0.0.1/")
    }

    @Test
    fun `IPv4 address with empty port treats trailing colon as punctuation`() {
        // A bare trailing colon after a host is far more likely to be prose
        // punctuation ("see http://127.0.0.1:") than an empty port, which is
        // not a fetchable URI anyway. The colon is excluded from the match.
        val input = "http://127.0.0.1:"

        val uriMatch = parser.endOfUri(input, 0)

        assertUriMatch("http://127.0.0.1", uriMatch)
    }

    @Test
    fun `IPv4 address with port`() {
        assertValidUri("http://127.0.0.1:524/")
    }

    @Test
    fun `IPv6 address`() {
        assertValidUri("http://[FEDC:BA98:7654:3210:FEDC:BA98:7654:3210]")
    }

    @Test
    fun `IPv6 address with port`() {
        assertValidUri("http://[FEDC:BA98:7654:3210:FEDC:BA98:7654:3210]:80")
    }

    @Test
    fun `IPv6 address with trailing slash`() {
        assertValidUri("http://[1080:0:0:0:8:800:200C:417A]/")
    }

    @Test
    fun `IPv6 address with end compression`() {
        assertValidUri("http://[3ffe:2a00:100:7031::1]")
    }

    @Test
    fun `IPv6 address with begin compression`() {
        assertValidUri("http://[1080::8:800:200C:417A]/")
    }

    @Test
    fun `IPv6 address with compression port`() {
        assertValidUri("http://[::FFFF:129.144.52.38]:80/")
    }

    @Test
    fun `IPv6 address with prepended compression`() {
        assertValidUri("http://[::192.9.5.5]/")
    }

    @Test
    fun `IPv6 address with trailing IP4 and port`() {
        assertValidUri("http://[::192.9.5.5]:80/")
    }

    @Test
    fun `IPv6 without closing square bracket`() {
        assertInvalidUri("http://[1080:0:0:0:8:80:200C:417A/")
    }

    @Test
    fun `IPv6 invalid closing square bracket`() {
        assertInvalidUri("http://[1080:0:0:0:8:800:270C:417A/]")
    }

    @Test
    fun `domain with trailing space`() {
        val text = "http://google.com/ "

        val uriMatch = parser.endOfUri(text, 0)

        assertUriMatch("http://google.com/", uriMatch)
    }

    @Test
    fun `domain with trailing newline`() {
        val text = "http://google.com/\n"

        val uriMatch = parser.endOfUri(text, 0)

        assertUriMatch("http://google.com/", uriMatch)
    }

    @Test
    fun `domain with trailing angle bracket`() {
        val text = "<http://google.com/>"

        val uriMatch = parser.endOfUri(text, 1)

        assertUriMatch("http://google.com/", uriMatch, 1)
    }

    @Test
    fun `URI at the end of input`() {
        val prefix = "prefix "
        val uri = "http://google.com/"
        val text = prefix + uri

        val uriMatch = parser.endOfUri(text, prefix.length)

        assertUriMatch("http://google.com/", uriMatch, prefix.length)
    }

    @Test
    fun `URI in middle of input`() {
        val prefix = "prefix "
        val uri = "http://google.com/"
        val postfix = " postfix"
        val text = prefix + uri + postfix

        val uriMatch = parser.endOfUri(text, prefix.length)

        assertUriMatch("http://google.com/", uriMatch, prefix.length)
    }

    @Test
    fun `URI wrapped in parentheses`() {
        val input = "(https://domain.example/)"

        val uriMatch = parser.endOfUri(input, 1)

        assertUriMatch("https://domain.example/", uriMatch, 1)
    }

    @Test
    fun `URI containing parentheses`() {
        val input = "https://domain.example/(parentheses)"

        val uriMatch = parser.endOfUri(input, 0)

        assertUriMatch("https://domain.example/(parentheses)", uriMatch, 0)
    }

    @Test
    fun `URI containing parentheses wrapped in parentheses`() {
        val input = "(https://domain.example/(parentheses))"

        val uriMatch = parser.endOfUri(input, 1)

        assertUriMatch("https://domain.example/(parentheses)", uriMatch, 1)
    }

    @Test
    fun `URI ending in dot at end of text`() {
        val input = "URL: https://domain.example/path."

        val uriMatch = parser.endOfUri(input, 5)

        assertUriMatch("https://domain.example/path", uriMatch, 5)
    }

    @Test
    fun `URI ending in dot with additional text`() {
        val input = "URL: https://domain.example/path. Some other text"
        val uriMatch = parser.endOfUri(input, 5)
        assertUriMatch("https://domain.example/path", uriMatch, 5)
    }

    @Test
    fun `URI ending in multiple trailing punctuation characters`() {
        val input = "URL: https://domain.example/path,;"

        val uriMatch = parser.endOfUri(input, 5)

        assertUriMatch("https://domain.example/path", uriMatch, 5)
    }

    @Test
    fun `URI wrapped in angle brackets ending in dot`() {
        val input = "URL: <https://domain.example/path.>"

        val uriMatch = parser.endOfUri(input, 6)

        assertUriMatch("https://domain.example/path.", uriMatch, 6)
    }

    @Test
    fun `URI wrapped in parentheses ending in dot`() {
        val input = "URL: (https://domain.example/path.)"

        val uriMatch = parser.endOfUri(input, 6)

        assertUriMatch("https://domain.example/path.", uriMatch, 6)
    }

    @Test
    fun `URI wrapped in parentheses followed by a dot`() {
        val input = "URL: (https://domain.example/path)."

        val uriMatch = parser.endOfUri(input, 6)

        assertUriMatch("https://domain.example/path", uriMatch, 6)
    }

    @Test
    fun `URI wrapped in parentheses followed by a dot and some other text`() {
        val input = "URL: (https://domain.example/path). Some other text"

        val uriMatch = parser.endOfUri(input, 6)

        assertUriMatch("https://domain.example/path", uriMatch, 6)
    }

    @Test
    fun `URI wrapped in parentheses followed by a comma`() {
        val input = "(https://discourse.llvm.org/t/rfc-clang-with-gcc2-c-abi/90825),"

        val uriMatch = parser.endOfUri(input, 1)

        assertUriMatch("https://discourse.llvm.org/t/rfc-clang-with-gcc2-c-abi/90825", uriMatch, 1)
    }

    @Test
    fun `URI wrapped in parentheses followed by an apostrophe`() {
        val input = "(https://discourse.llvm.org/t/rfc-yet-another-strict-fp/90798)'"

        val uriMatch = parser.endOfUri(input, 1)

        assertUriMatch("https://discourse.llvm.org/t/rfc-yet-another-strict-fp/90798", uriMatch, 1)
    }

    @Test
    fun `URI wrapped in parentheses followed by a question mark and some other text`() {
        val input = "URL: (https://domain.example/path)? Some other text"

        val uriMatch = parser.endOfUri(input, 6)

        assertUriMatch("https://domain.example/path", uriMatch, 6)
    }

    @Test
    fun `negative 'startPos' value`() {
        assertFailure {
            parser.endOfUri("test", -1)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Invalid 'startPos' value")
    }

    @Test
    fun `out of bounds 'startPos' value`() {
        assertFailure {
            parser.endOfUri("test", 4)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Invalid 'startPos' value")
    }

    private fun assertValidUri(uri: String) {
        val uriMatch = parser.endOfUri(uri, 0)

        assertUriMatch(uri, uriMatch)
    }

    private fun assertUriMatch(uri: String, end: Int?, offset: Int = 0) {
        assertThat(end).isNotNull().isEqualTo(offset + uri.length)
    }

    private fun assertInvalidUri(uri: String) {
        val uriMatch = parser.endOfUri(uri, 0)
        assertThat(uriMatch).isNull()
    }
}

class MessageHtmlThemeSlotTest {
    private val slot = MessageHtmlThemeSlot.HEAD_PREFIX_HTML
    private val css = ":where(html) { color: #010203ff; }"
    private val display = DisplayHtml(
        HtmlSettings(useDarkMode = false),
        object : CssClassNameProvider {
            override val defaultNamespaceClassName = "app"
            override val rootClassName = "app-root"
            override val mainContentClassName = "app-main"
            override val plainTextMessagePreClassName = "app-plain"
            override val signatureClassName = "app-signature"
        },
        emptyList(),
    )

    @Test
    fun `long generated plain dispatch preserves exact body markup and both image policies`() {
        val plain = "Résumé &amp; quoted text\n".repeat(8192)
        val original = display.wrapPlainTextForReader("<pre>$plain</pre>")
        val defaults = ".reader{color:#112233ff}\n".repeat(48)
        val prefix = "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">"
        for (allowRemote in listOf(false, true)) {
            var calls = 0
            val projected = MessageHtmlThemeSlot.projectReader(original, css, allowRemote) {
                calls++
                defaults
            }
            val expected = original.replaceFirst("<html ", "<html data-email-reader ")
                .replaceFirst("<head>", "<head>" + (if (allowRemote) "" else prefix) + "<style>$css</style>")
                .replaceFirst(slot, slot.replace("--><!--", "--><style>$defaults</style><!--"))
            assertEquals(expected, projected)
            assertEquals(1, calls)
        }
    }

    @Test
    fun `blocked reader policy precedes authored style and image content`() {
        val authored = "<style>div { background-image: url(https://probe.invalid/image) }</style>"
        val local = "<img src=\"cid:attached-image\">"
        val original = "<!doctype html><html><head>$authored</head><body>$local</body></html>"
        val projected = requireNotNull(MessageHtmlThemeSlot.projectReader(original, "canvas", false) { "" })
        val policy = "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">"
        assertTrue(projected.contains("<head>$policy<style>canvas</style>$authored"))
        assertTrue(projected.contains(local))

        val allowed = requireNotNull(MessageHtmlThemeSlot.projectReader(original, "canvas", true) { "" })
        assertEquals(allowed, projected.replace(policy, ""))
        assertFalse(allowed.contains(policy))
    }

    @Test
    fun `authored root class survives cleaning and both reader image policies`() {
        val classes = """News daily&amp;digest &quot;edition&quot; &lt;html&gt;"""
        val style = "<style>.News body { color: navy }</style>"
        val source = """<!doctype html><html class="$classes" title="discard"><head>$slot$style</head><body>Mail</body></html>"""
        val html = HtmlProcessor(emptySet(), display).processForDisplay(source)
        assertFalse(MessageHtmlThemeSlot.isGeneratedReaderDocument(html))
        for (allowRemote in listOf(false, true)) {
            val projected = requireNotNull(MessageHtmlThemeSlot.projectReader(html, "canvas", allowRemote) { error("authored") })
            assertTrue(projected.contains("""<html data-email-reader class="$classes"><head>"""))
            val policy = """<meta http-equiv="Content-Security-Policy" content="img-src cid: data:">"""
            assertTrue(projected.contains("<head>" + (if (allowRemote) "" else policy) + "<style>canvas</style>$style"))
            assertFalse(projected.contains("discard"))
        }
    }

    @Test
    fun `bound applies after escaping and extra root attributes do not form a recognized shell`() {
        val processor = HtmlProcessor(emptySet(), display)
        fun clean(value: String) = processor.processForDisplay("""<html class="$value"><head></head><body>Mail</body></html>""")
        val max = 504 // The serialized class="..." attribute adds eight characters.
        val atLimit = clean("a".repeat(max))
        assertTrue(atLimit.startsWith("<html class="))
        assertTrue(MessageHtmlThemeSlot.projectReader(atLimit, "canvas", false) { "" } != null)
        for (value in listOf("a".repeat(max + 1), "&amp;".repeat(max / 5 + 1))) {
            val omitted = clean(value)
            assertTrue(omitted.startsWith("<html><head>"))
            assertTrue(MessageHtmlThemeSlot.projectReader(omitted, "canvas", false) { "" } != null)
        }
        for (root in listOf("""<html class="a" title="extra">""", """<html class="bad<html">""",
            """<html class="${"x".repeat(max + 1)}">""")) {
            val invalid = "$root<head>$slot</head><body>Mail</body></html>"
            assertEquals(null, MessageHtmlThemeSlot.projectReader(invalid, "canvas", false) { "" })
            assertFalse(MessageHtmlThemeSlot.isGeneratedReaderDocument(invalid))
        }
    }

    @Test
    fun `unrecognized reader shell cannot affirm image policy`() {
        val invalid = "<html><body><head></head><img src=\"https://probe.invalid/image\"></body></html>"
        assertEquals(null, MessageHtmlThemeSlot.projectReader(invalid, "canvas", false) { "" })
        assertEquals(null, MessageHtmlThemeSlot.projectReader(invalid, "canvas", true) { "" })
    }

    @Test
    fun `reader canvas precedes authored styles and only generated plain text gets its extra defaults`() {
        val body = """<body style="background:#fff;padding:24px"><p>Author</p></body>"""
        val html = "<html><head><style>body {margin:12px}</style></head>$body</html>"
        val projected = MessageHtmlThemeSlot.projectReader(html, "canvas") { error("Sender HTML is not generated text") }
        assertEquals("<html data-email-reader><head><style>canvas</style>" + html.substringAfter("<head>"), projected)
        val status = MessageHtmlThemeSlot.projectReader(display.wrapStatusMessage("Status"), "canvas") { css }
        assertTrue(status.contains("<style>$css</style>"))
        assertTrue(status.contains("<html data-email-reader dir=\"auto\">"))
    }

    @Test
    fun `ordinary sanitized sender HTML does not admit native defaults`() {
        val authored = "<html><head><style>* {color: red}</style></head>" +
            "<body bgcolor=\"white\" text=\"black\"><a href=\"cid:part1\">link</a></body></html>"
        val original = HtmlProcessor(emptySet(), display).processForDisplay(authored)
        assertFalse(MessageHtmlThemeSlot.isGeneratedReaderDocument(original))
        val projected = MessageHtmlThemeSlot.project(original, css)
        assertEquals(original, projected)
        assertFalse(original.contains(slot))
        assertFalse(projected.contains(css))
    }

    @Test
    fun `authored previews stay unchanged and only app status opts in`() {
        val content = "<p style=\"color: red\">Draft &amp; signature</p>"
        val original = display.wrapMessageContent(content)
        val projected = MessageHtmlThemeSlot.project(original, css)
        assertTrue(projected.contains(content))
        assertEquals(original, projected)
        assertFalse(projected.contains(slot))
        val status = display.wrapStatusMessage("Empty")
        assertTrue(status.contains("var(${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}, grey)"))
        assertTrue(MessageHtmlThemeSlot.project(status, css).contains("<style>$css</style>"))
    }

    @Test
    fun `misplaced fake and nonempty slots never change message bytes`() {
        val cases = listOf(
            "<html><head></head><body>$slot</body></html>",
            "<html><head><style>/* $slot */</style></head><body>text</body></html>",
            "<html><head><meta name=\"x\" content=\"$slot\"></head><body>text</body></html>",
            "<html><body><head>$slot</head>text</body></html>",
            "<html data-x=\"<head>$slot\"><head></head><body>text</body></html>",
            display.wrapStatusMessage("body").replace(slot, slot.replace("--><!--", "-->kept<!--")),
        )
        cases.forEach {
            assertEquals(it, MessageHtmlThemeSlot.project(it, css))
            assertFalse(MessageHtmlThemeSlot.isGeneratedReaderDocument(it))
        }
    }

    @Test
    fun `projection is once per display copy and current scheme can be chosen from original`() {
        val original = display.wrapStatusMessage("body")
        assertTrue(MessageHtmlThemeSlot.isGeneratedReaderDocument(original))
        val first = MessageHtmlThemeSlot.project(original, css)
        assertEquals(first, MessageHtmlThemeSlot.project(first, "different"))
        val second = MessageHtmlThemeSlot.project(original, ":where(html) {color: blue}")
        assertTrue(second.contains("{color: blue}"))
        assertFalse(second.contains(css))
        assertTrue(original.contains(slot))
    }

    @Test
    fun `explicit generated pipeline retains HTML5 and legacy doctype bytes`() {
        val doctypes = listOf(
            "<!doctype html>",
            "<!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\" " +
                "\"http://www.w3.org/TR/html4/loose.dtd\">",
            "<!DOCTYPE html SYSTEM 'https://example.test/document.dtd'>",
        )
        doctypes.forEach { doctype ->
            val source = "$doctype<html><head><style>body {color: red}</style></head>" +
                "<body bgcolor=\"white\"><p>Authored</p></body></html>"
            val original = HtmlProcessor(emptySet(), display).processGeneratedContentForDisplay(source)
            assertTrue(original.startsWith("<!doctype", ignoreCase = true))
            val projected = MessageHtmlThemeSlot.project(original, css)
            assertTrue(projected.contains("<style>$css</style>"))
            assertEquals(original, projected.replace("<style>$css</style>", ""))
            assertEquals(
                original.substringBefore("<html>"),
                projected.substringBefore("<html>"),
            )
        }
    }

    @Test
    fun `quoted doctype delimiters and fake head slots are not treated as generated shell`() {
        val doctype = "<!DOCTYPE html PUBLIC \"<html><head>$slot >\" " +
            "'https://example.test/a>b'>"
        val original = "$doctype<html><head>$slot</head><body>Authored</body></html>"
        val projected = MessageHtmlThemeSlot.project(original, css)
        assertTrue(projected.startsWith(doctype))
        assertTrue(projected.contains("<style>$css</style>"))
        assertEquals(original, projected.replace("<style>$css</style>", ""))
        val malformed = listOf(
            "<!DOCTYPE html PUBLIC \"unterminated ><html><head>$slot</head>",
            "<!DOCTYPEhtml><html><head>$slot</head>",
            "<!DOCTYPE html <html><head>$slot</head>",
        )
        malformed.forEach { assertEquals(it, MessageHtmlThemeSlot.project(it, css)) }
    }

}
