package app.smallthings.email.legacy.mail.internet

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class PartExtensionsTest {
    @Test
    fun `declared attachment name respects extended continuations and a present empty filename`() {
        val part = MimeBodyPart.create(null, "application/pdf; name=fallback.pdf")
        part.setHeader("Content-Disposition", "attachment; filename*0*=UTF-8''caf%C3%A9; filename*1=.pdf")
        assertThat(part.resolveAttachmentName()).isEqualTo("café.pdf")
        part.setHeader("Content-Disposition", "attachment; filename=\"\"")
        assertThat(part.resolveAttachmentName()).isEqualTo("")
        part.setHeader("Content-Disposition", "attachment; size=12")
        assertThat(part.resolveAttachmentName()).isEqualTo("fallback.pdf")
    }

    @Test
    fun `get charset without charset parameter`() {
        assertGetCharset(headerValue = "text/plain", expectedCharset = null)
    }

    @Test
    fun `get charset with single charset parameter`() {
        assertGetCharset(headerValue = "text/plain; charset=UTF-8", expectedCharset = "utf-8")
    }

    @Test
    fun `get charset with single quoted charset parameter`() {
        assertGetCharset(headerValue = "text/plain; charset=\"iso-8859-1\"", expectedCharset = "ISO-8859-1")
    }

    @Test
    fun `get charset with two charset parameters where values match exactly`() {
        assertGetCharset(headerValue = "text/plain; charset=utf-8; charset=utf-8", expectedCharset = "utf-8")
    }

    @Test
    fun `get charset with two charset parameters where values differ in case`() {
        assertGetCharset(headerValue = "text/plain; charset=utf-8; charset=UTF-8", expectedCharset = "utf-8")
    }

    @Test
    fun `get charset with two charset parameters where values differ in quoting`() {
        assertGetCharset(headerValue = "text/plain; charset=utf-8; charset=\"utf-8\"", expectedCharset = "utf-8")
    }

    @Test
    fun `get charset with two charset parameters with conflicting values`() {
        assertGetCharset(headerValue = "text/plain; charset=utf-8; charset=iso-8859-1", expectedCharset = null)
    }

    @Test
    fun `get charset with extended parameter syntax`() {
        assertGetCharset(headerValue = "text/plain; charset*=us-ascii'en-us'utf-8", expectedCharset = null)
    }

    private fun assertGetCharset(headerValue: String, expectedCharset: String?) {
        val part = MimeBodyPart.create(null, headerValue)

        val charset = part.charset

        assertThat(charset).isEqualTo(other = expectedCharset, ignoreCase = true)
    }
}
