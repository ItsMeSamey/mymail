package app.smallthings.email.legacy.message.html

import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageHtmlThemeSlotTest {
    private val slot = MessageHtmlThemeSlot.HEAD_PREFIX_HTML
    private val css = ":where(html) { color: #010203ff; }"
    private val display = DisplayHtml(
        HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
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
