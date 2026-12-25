package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.message.MessageCreationHelper
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Test

class BasicPartInfoExtractorTest {
    private val basicPartInfoExtractor = BasicPartInfoExtractor()

    @Test
    fun `stored metadata retains 64-bit header size and uses a decoded filename`() {
        val part = createPart("application/octet-stream", "attachment; size=2147483648")
        val stored = basicPartInfoExtractor.extractPartInfo(part)
        assertThat(stored.displayName).isEqualTo("noname")
        assertThat(stored.size).isEqualTo(2147483648L)

        part.setHeader("Content-Disposition", "attachment; filename*=UTF-8''R%C3%A9sum%C3%A9.pdf")
        assertThat(basicPartInfoExtractor.extractDisplayName(part)).isEqualTo("Résumé.pdf")
    }

    @Test
    fun `extractPartInfo with 'filename' parameter in Content-Disposition header`() {
        val part = createPart(
            contentType = "application/octet-stream",
            contentDisposition = "attachment; filename=\"attachment_name.txt\"; size=23",
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("attachment_name.txt")
        assertThat(partInfo.size).isEqualTo(23L)
    }

    @Test
    fun `extractPartInfo with 'name' parameter in Content-Type header`() {
        val part = createPart(
            contentType = "image/jpeg; name=\"attachment.jpeg\"",
            contentDisposition = "attachment; size=42",
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("attachment.jpeg")
        assertThat(partInfo.size).isEqualTo(42L)
    }

    @Test
    fun `extractPartInfo without display name and size`() {
        val part = createPart(contentType = "text/plain", contentDisposition = "attachment")

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("noname.txt")
        assertThat(partInfo.size).isNull()
    }

    @Test
    fun `extractPartInfo without display name and unknown mime type`() {
        val part = createPart(contentType = "x-made-up/unknown", contentDisposition = "attachment")

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("noname")
        assertThat(partInfo.size).isNull()
    }

    @Test
    fun `extractPartInfo with missing Content-Disposition header`() {
        val part = createPart(
            contentType = "application/octet-stream; name=\"attachment.dat\"",
            contentDisposition = null,
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("attachment.dat")
        assertThat(partInfo.size).isNull()
    }

    @Test
    fun `extractPartInfo with missing Content-Disposition header and name`() {
        val part = createPart(
            contentType = "application/octet-stream",
            contentDisposition = null,
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("noname")
        assertThat(partInfo.size).isNull()
    }

    @Test
    fun `extractPartInfo without any relevant headers`() {
        val part = createPart(
            contentType = null,
            contentDisposition = null,
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("noname.txt")
        assertThat(partInfo.size).isNull()
    }

    @Test
    fun `extractPartInfo with invalid Content-Disposition header`() {
        val part = createPart(
            contentType = "application/octet-stream",
            contentDisposition = "something; <invalid>",
        )

        val partInfo = basicPartInfoExtractor.extractPartInfo(part)

        assertThat(partInfo.displayName).isEqualTo("noname")
        assertThat(partInfo.size).isNull()
    }

    private fun createPart(contentType: String?, contentDisposition: String?): Part {
        return MimeBodyPart().apply {
            if (contentType != null) {
                addHeader("Content-Type", contentType)
            }

            if (contentDisposition != null) {
                addHeader("Content-Disposition", contentDisposition)
            }
        }
    }
}

class PreviewTextExtractorTest {
    private val previewTextExtractor = PreviewTextExtractor()

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun plainAndHtmlKeepTheirOwnCleanupOrder() {
        val markup = "first<br>&gt; quoted"
        assertThat(PreviewTextBackend.excerpt(markup, html = false)).isEqualTo("first > quoted")
        assertThat(PreviewTextBackend.excerpt(markup, html = true)).isEqualTo("first")
    }

    @Test
    fun plainPreviewStillProjectsProseAndPreservesJavaCodeUnitBudget() {
        val decomposed = "e\u0301"
        assertThat(PreviewTextBackend.excerpt("a\u00adb\uD800$decomposed", html = false))
            .isEqualTo("ab\uFFFD$decomposed")
        val head = "a".repeat(510)
        assertThat(PreviewTextBackend.excerpt(head + "\uD83D\uDC8Ctail", html = false))
            .isEqualTo(head + "\uD83D\u2026")
    }

    @Test
    fun extractPreview_withoutBody_returnsNoDecodedText() {
        val part = MimeBodyPart(null, "text/plain")

        assertThat(previewTextExtractor.extractPreview(part)).isNull()
    }

    @Test
    fun extractPreview_withSimpleTextPlain() {
        val text = "The quick brown fox jumps over the lazy dog"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo(text)
    }

    @Test
    fun extractPreview_withSimpleTextHtml() {
        val text = "<b>The quick brown fox jumps over the lazy dog</b>"
        val part = MessageCreationHelper.createTextPart("text/html", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("The quick brown fox jumps over the lazy dog")
    }

    @Test
    fun extractPreview_withLongTextPlain() {
        val text = "" +
            "10--------20--------30--------40--------50--------" +
            "60--------70--------80--------90--------100-------" +
            "110-------120-------130-------140-------150-------" +
            "160-------170-------180-------190-------200-------" +
            "210-------220-------230-------240-------250-------" +
            "260-------270-------280-------290-------300-------" +
            "310-------320-------330-------340-------350-------" +
            "360-------370-------380-------390-------400-------" +
            "410-------420-------430-------440-------450-------" +
            "460-------470-------480-------490-------500-------" +
            "510-------520-------"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo(text.substring(0, 511) + "…")
    }

    @Test
    fun extractPreview_shouldStripSignature() {
        val text =
            """
            |Some text
            |$SIGNATURE_DELIMITER
            |Signature
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Some text")
    }

    @Test
    fun extractPreview_shouldStripHorizontalLine() {
        val text =
            """
            |line 1
            |----
            |line 2
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("line 1 line 2")
    }

    @Test
    fun extractPreview_shouldStripQuoteHeaderAndQuotedText() {
        val text =
            """
            |some text
            |
            |On 01/02/03 someone wrote:
            |> some quoted text
            |> some other quoted text
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("some text")
    }

    @Test
    fun extractPreview_shouldStripGenericQuoteHeader() {
        val text =
            """
            |Am 13.12.2015 um 23:42 schrieb Hans:
            |> hallo
            |hi there
            |
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("hi there")
    }

    @Test
    fun extractPreview_shouldStripHorizontalRules() {
        val text =
            """
            |line 1------------------------------
            |line 2
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("line 1 line 2")
    }

    @Test
    fun extractPreview_shouldReplaceUrl() {
        val text = "some url: https://thunderbird.net/"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("some url: ...")
    }

    @Test
    fun extractPreview_withTextPlain_shouldParseHtml() {
        val text = "some <b>HTML</b> text"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("some HTML text")
    }

    @Test
    fun extractPreview_withTextPlainContainingAngleBracketContent_shouldTreatItAsHtml() {
        val text = "Contact Alice <alice@example.com>"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Contact Alice")
    }

    @Test
    fun extractPreview_withTextPlain_shouldDecodeHtmlEntities() {
        val text = "Tom &amp; Jerry&nbsp;are friends"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Tom & Jerry are friends")
    }

    @Test
    fun extractPreview_withZeroWidthCharacters_shouldRemoveThem() {
        val text = "Actual\u034F\u200C\u200C\u200C preview text"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Actual preview text")
    }

    @Test
    fun extractPreview_withZeroWidthHtmlEntities_shouldRemoveThem() {
        val text = "Actual &#847;&#847; preview text"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Actual preview text")
    }

    @Test
    fun extractPreview_withParsedHtmlLink_shouldRemoveUrl() {
        val text = """read <a href="https://thunderbird.net/">Email</a>"""
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("read Email")
    }

    @Test
    fun extractPreview_withParenthesizedUrl_shouldRemoveUrl() {
        val text = "some image: ( https://thunderbird.net/logo.png )"
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("some image:")
    }

    @Test
    fun extractPreview_forwardedMessage() {
        val text =
            """
            |Here is the forwarded message:
            |
            |-----Original Message-----
            |From: alice@example.com
            |Sent: Monday, January 1, 2024 10:00 AM
            |To: bob@example.com
            |Subject: Hello
            |
            |This is the original content.
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Here is the forwarded message: […] This is the original content.")
    }

    @Test
    fun extractPreview_withHtmlForwardedMessageAsTextPlain() {
        val text =
            """
            |<html>
            |<body>
            |Here is the forwarded message:<br>
            |<br>
            |-----Original Message-----<br>
            |From: alice@example.com<br>
            |Sent: Monday, January 1, 2024 10:00 AM<br>
            |To: bob@example.com<br>
            |Subject: Hello<br>
            |<br>
            |This is the original content.
            |</body>
            |</html>
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Here is the forwarded message: […] This is the original content.")
    }

    @Test
    fun extractPreview_shouldCollapseAndTrimWhitespace() {
        val text = " whitespace     is\t\tfun  "
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("whitespace is fun")
    }

    @Test
    fun extractPreview_lineEndingWithColon() {
        val text =
            """
            |Here's a list:
            |- item 1
            |- item 2
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Here's a list: - item 1 - item 2")
    }

    @Test
    fun extractPreview_inlineReplies() {
        val text =
            """
            |On 2020-09-30 at 03:12 Bob wrote:
            |> Hi Alice
            |Hi Bob
            |
            |> How are you?
            |I'm fine. Thanks for asking.
            |
            |> Bye
            |See you tomorrow
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Hi Bob […] I'm fine. Thanks for asking. […] See you tomorrow")
    }

    @Test
    fun extractPreview_quoteHeaderContainingLineBreak() {
        val text =
            """
            |Reply text
            |
            |On 2020-09-30 at 03:12
            |Bob wrote:
            |> Quoted text
            """.trimMargin()
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("Reply text")
    }

    @Test
    fun extractPreview_emptyBody() {
        val text = ""
        val part = MessageCreationHelper.createTextPart("text/plain", text)

        val preview = previewTextExtractor.extractPreview(part)

        assertThat(preview).isEqualTo("")
    }

    private companion object {
        const val SIGNATURE_DELIMITER = "-- "
    }
}
