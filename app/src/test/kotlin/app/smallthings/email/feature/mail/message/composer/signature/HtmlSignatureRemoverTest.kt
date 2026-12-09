package app.smallthings.email.legacy.message.signature

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.message.html.HtmlHelper.extractText
import app.smallthings.email.legacy.message.signature.HtmlSignatureRemover.Companion.stripSignature
import app.smallthings.email.core.android.testing.removeNewlines
import org.junit.Test

class HtmlSignatureRemoverTest {
    @Test
    fun `signature-only body is removed but a signature inside a quotation is retained`() {
        val quoted = "<blockquote>old<br>-- <br>quoted signature</blockquote>"
        assertThat(stripSignature("-- <br>signature")).isEqualTo("<html><head></head></html>")
        assertThat(stripSignature(quoted + "<div><span>-- </span><br>signature</div>"))
            .isEqualTo("<html><head></head><body>" + quoted + "</body></html>")
    }

    @Test
    fun `signature after break delimiter without document wrapper`() {
        val html =
            """This is the body text<br>-- <br>Sent from my Android device with Email. Please excuse my brevity."""

        val withoutSignature = stripSignature(html)

        assertThat(extractText(withoutSignature)).isEqualTo("This is the body text")
    }

    @Test
    fun `signature div after break delimiter inside document`() {
        val html =
            """
            <html>
              <head>
                <meta http-equiv="content-type" content="text/html; charset=utf-8">
              </head>
              <body bgcolor="#FFFFFF" text="#000000">
                <p>This is the body text<br>
                </p>
                -- <br>
                <div class="moz-signature">Sent from my Android device with Email. Please excuse my brevity.</div>
              </body>
            </html>
            """.trimIndent()

        val withoutSignature = stripSignature(html)

        assertThat(extractText(withoutSignature)).isEqualTo("This is the body text")
    }

    @Test
    fun `signature before blockquote tag`() {
        val html =
            """
            <html>
            <head></head>
            <body>
            <div>
            This is the body text<br>
            -- <br>
            <blockquote>Sent from my Android device with Email. Please excuse my brevity.</blockquote>
            </div>
            </body>
            </html>
            """.trimIndent().removeNewlines()

        val withoutSignature = stripSignature(html)

        assertThat(withoutSignature).isEqualTo(
            """<html><head></head><body><div>This is the body text</div></body></html>""",
        )
    }

    @Test
    fun `should not strip signature inside blockquote tag`() {
        val html =
            """
            <html>
            <head></head>
            <body>
            <blockquote>
            This is some quoted text<br>
            -- <br>
            Inner signature
            </blockquote>
            <div>
            This is the body text
            </div>
            </body>
            </html>
            """.trimIndent().removeNewlines()

        val withoutSignature = stripSignature(html)

        assertThat(withoutSignature).isEqualTo(html)
    }

    @Test
    fun `signature between blockquote tags`() {
        val html =
            """
            <html>
            <head></head>
            <body>
            <blockquote>Some quote</blockquote>
            <div>This is the body text<br>
            -- <br>
            <blockquote>Sent from my Android device with Email. Please excuse my brevity.</blockquote>
            <br>-- <br>Signature inside signature
            </div>
            </body>
            </html>
            """.trimIndent().removeNewlines()

        val withoutSignature = stripSignature(html)

        assertThat(withoutSignature).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            <blockquote>Some quote</blockquote>
            <div>This is the body text</div>
            </body>
            </html>
            """.trimIndent().removeNewlines(),
        )
    }

    @Test
    fun `signature after last blockquote tag`() {
        val html =
            """
            <html>
            <head></head>
            <body>
            This is the body text<br>
            <blockquote>Some quote</blockquote>
            <br>
            -- <br>
            Sent from my Android device with Email. Please excuse my brevity.
            </body>
            </html>
            """.trimIndent().removeNewlines()

        val withoutSignature = stripSignature(html)

        assertThat(withoutSignature).isEqualTo(
            """
            <html>
            <head></head>
            <body>
            This is the body text<br>
            <blockquote>Some quote</blockquote>
            </body>
            </html>
            """.trimIndent().removeNewlines(),
        )
    }

    @Test
    fun `Email signature format`() {
        val html =
            """
            <!DOCTYPE html>
            <html>
            <body>
            This is the body text.<br>
            <br>
            <div class='k9mail-signature'>
            -- <br>
            And this is the signature text.
            </div>
            </body>
            </html>
            """.trimIndent().removeNewlines()

        val withoutSignature = stripSignature(html)

        assertThat(withoutSignature).isEqualTo(
            """
            <!doctype html>
            <html>
            <head></head>
            <body>
            This is the body text.<br>
            <br>
            </body>
            </html>
            """.trimIndent().removeNewlines(),
        )
    }

    @Test
    fun `signature delimiter with non-breaking space character entity`() {
        val html = "Body text<br>--&nbsp;<br>Signature text"

        val withoutSignature = stripSignature(html)

        assertThat(extractText(withoutSignature)).isEqualTo("Body text")
    }

    @Test
    fun `signature delimiter with non-breaking space`() {
        val html = "Body text<br>--\u00A0<br>Signature text"

        val withoutSignature = stripSignature(html)

        assertThat(extractText(withoutSignature)).isEqualTo("Body text")
    }
}
