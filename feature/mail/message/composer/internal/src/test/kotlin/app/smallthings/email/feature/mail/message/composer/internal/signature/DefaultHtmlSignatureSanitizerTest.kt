package app.smallthings.email.feature.mail.message.composer.internal.signature

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test

class DefaultHtmlSignatureSanitizerTest {

    private val testSubject = DefaultHtmlSignatureSanitizer()

    @Test
    fun `sanitize should return empty string when input is empty`() {
        // Arrange
        val input = ""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).isEmpty()
    }

    @Test
    fun `sanitize should return input unchanged when input is plain text`() {
        // Arrange
        val input = "Just some text"

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).isEqualTo("Just some text")
    }

    @Test
    fun `sanitize should keep basic formatting tags`() {
        // Arrange
        // language=html
        val input = "<p>Hello <b>world</b></p>"

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        // language=html
        assertThat(result).contains("<b>world</b>")
    }

    @Test
    fun `sanitize should keep anchor when href uses https protocol`() {
        // Arrange
        // language=html
        val input = """<a href="https://example.com">example</a>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        // language=html
        assertThat(result).contains("""href="https://example.com"""")
        // language=html
        assertThat(result).contains(">example</a>")
    }

    @Test
    fun `sanitize should keep anchor when href uses mailto protocol`() {
        // Arrange
        // language=html
        val input = """<a href="mailto:someone@example.com">mail me</a>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).contains("""href="mailto:someone@example.com"""")
    }

    @Test
    fun `sanitize should keep image when src uses https protocol`() {
        // Arrange
        // language=html
        val input = """<img src="https://example.com/logo.png" alt="logo">"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).contains("""src="https://example.com/logo.png"""")
        assertThat(result).contains("""alt="logo"""")
    }

    @Test
    fun `sanitize should keep image when src uses cid protocol`() {
        // Arrange
        // language=html
        val input = """<img src="cid:logo@example.com" alt="">"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        // language=html
        assertThat(result).contains("""src="cid:logo@example.com"""")
    }

    @Test
    fun `sanitize should keep inline style attribute`() {
        // Arrange
        // language=html
        val input = """<span style="color: red;">red</span>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        // language=html
        assertThat(result).contains("""style="color: red;"""")
    }

    @Test
    fun `sanitize should remove script element`() {
        // Arrange
        // language=html
        val input = "<p>Hi</p><script>alert('xss')</script>"

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).contains("<p>Hi</p>")
        assertThat(result).doesNotContain("script")
        assertThat(result).doesNotContain("alert")
    }

    @Test
    fun `sanitize should remove iframe element`() {
        // Arrange
        // language=html
        val input = """<iframe src="https://evil.example"></iframe>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).doesNotContain("iframe")
    }

    @Test
    fun `sanitize should remove object element`() {
        // Arrange
        // language=html
        val input = """<object data="https://evil.example/payload"></object>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).doesNotContain("object")
    }

    @Test
    fun `sanitize should remove embed element`() {
        // Arrange
        // language=html
        val input = """<embed src="https://evil.example/payload">"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).doesNotContain("embed")
    }

    @Test
    fun `sanitize should remove inline event handler attribute`() {
        // Arrange
        // language=html
        val input = """<a href="https://example.com" onclick="alert(1)">click</a>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        // language=html
        assertThat(result).contains("""href="https://example.com"""")
        assertThat(result).doesNotContain("onclick")
        assertThat(result).doesNotContain("alert")
    }

    @Test
    fun `sanitize should remove href when anchor uses javascript protocol`() {
        // Arrange
        // language=html
        val input = """<a href="javascript:alert(1)">click</a>"""

        // Act
        val result = testSubject.sanitize(input)

        // Assert
        assertThat(result).doesNotContain("javascript")
        assertThat(result).doesNotContain("alert")
    }


    @Test
    fun `sanitize preserves valid tables`() {
        val input = "<table><thead><tr><th>A</th><th>B</th></tr></thead><tbody><tr><td colspan=\"2\">C</td></tr></tbody></table>"
        val expected = "<table>\n <thead>\n  <tr>\n   <th>A</th>\n   <th>B</th>\n  </tr>\n </thead>\n <tbody>\n  <tr>\n   <td colspan=\"2\">C</td>\n  </tr>\n </tbody>\n</table>"

        assertThat(testSubject.sanitize(input)).isEqualTo(expected)
    }

    @Test
    fun `sanitize preserves Unicode and signature styling`() {
        val cases = listOf(
            "Regards — résumé 你好 مرحبا 👩🏽‍💻" to "Regards — résumé 你好 مرحبا 👩🏽‍💻",
            "<div class=\"signature\" dir=\"rtl\" style=\"color: red; font-size: 12px\">שלום</div>" to "<div class=\"signature\" dir=\"rtl\" style=\"color: red; font-size: 12px\">שלום</div>",
        )

        for ((input, expected) in cases) {
            assertThat(testSubject.sanitize(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `sanitize preserves inline cid and data image sources`() {
        val cases = listOf(
            "<img src=\"cid:photo@example.invalid\">x" to "<img src=\"cid:photo@example.invalid\">x",
            "<img src=\"data:image/png;base64,AAAA\">x" to "<img src=\"data:image/png;base64,AAAA\">x",
        )

        for ((input, expected) in cases) {
            assertThat(testSubject.sanitize(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `sanitize retains the existing relaxed ftp link protocol`() {
        val input = "<a href=\"ftp://example.invalid/x\">x</a>"
        val expected = "<a href=\"ftp://example.invalid/x\">x</a>"

        assertThat(testSubject.sanitize(input)).isEqualTo(expected)
    }

    @Test
    fun `sanitize removes obfuscated script URL protocols`() {
        val cases = listOf(
            "<a href=\"JaVaScRiPt:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"java\nscript:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"java\tscript:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"java\rscript:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"&#106;avascript:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"jav&#x61;script:alert(1)\">x</a>" to "<a>x</a>",
            "<a href=\"javascript&#58;alert(1)\">x</a>" to "<a>x</a>",
        )

        for ((input, expected) in cases) {
            assertThat(testSubject.sanitize(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `sanitize removes event attributes while retaining allowed content`() {
        val input = "<div onclick=\"alert(1)\"><img src=\"cid:photo\" onerror=\"x()\"><a href=\"https://example.invalid\" onmouseover=\"x()\">link</a></div>"
        val expected = "<div>\n <img src=\"cid:photo\"><a href=\"https://example.invalid\">link</a>\n</div>"

        assertThat(testSubject.sanitize(input)).isEqualTo(expected)
    }

    @Test
    fun `sanitize rejects malformed scheme-only network URLs`() {
        val cases = listOf(
            "<a href=\"https:example.invalid\">x</a>" to "<a>x</a>",
            "<img src=\"https:example.invalid\">x" to "<img>x",
        )

        for ((input, expected) in cases) {
            assertThat(testSubject.sanitize(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `sanitize normalizes malformed table text using the mail parser`() {
        // Text directly inside table elements is invalid HTML and is foster-parented before the table.
        val cases = listOf(
            "x<table>word<tr><td>cell</td></tr>end</table>y" to "xwordend\n<table>\n <tbody>\n  <tr>\n   <td>cell</td>\n  </tr>\n </tbody>\n</table>\ny",
            "<table style=\"color: red\" class=\"s\" dir=\"rtl\" id=\"x\" lang=\"en\" onclick=\"evil()\" onload=\"evil()\" tabindex=\"1\" data-x=\"z\" title=\"title\">text</table>" to "text\n<table style=\"color: red\" class=\"s\" dir=\"rtl\"></table>",
            "<table>&lt;script&gt;</table>" to "&lt;script&gt;\n<table></table>",
        )

        for ((input, expected) in cases) {
            assertThat(testSubject.sanitize(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `sanitize treats invalid HTML CDATA using the mail parser`() {
        // CDATA is invalid in an HTML body; this explicitly records the parser normalization.
        val input = "<![CDATA[<img src=x onerror=x>]]><p>x</p>"
        val expected = "]]&gt;\n<p>x</p>"

        assertThat(testSubject.sanitize(input)).isEqualTo(expected)
    }
}
