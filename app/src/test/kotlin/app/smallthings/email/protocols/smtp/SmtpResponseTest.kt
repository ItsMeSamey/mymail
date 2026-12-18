package app.smallthings.email.legacy.mail.transport.smtp

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class SmtpResponseTest {
    @Test
    fun `log code only for empty reply`() {
        val response = SmtpResponse(replyCode = 200, enhancedStatusCode = null, texts = emptyList())

        assertThat(response.toLogString(linePrefix = "SMTP <<< ")).isEqualTo("SMTP <<< 200")
    }

    @Test
    fun `keep diagnostics but omit all reply lines containing sender and auth data`() {
        val response = SmtpResponse(
            replyCode = 535,
            enhancedStatusCode = EnhancedStatusCode(
                statusClass = StatusCodeClass.PERMANENT_FAILURE, subject = 7, detail = 8,
            ),
            texts = listOf("synthetic-auth-response", "recipient@example.invalid"),
        )

        assertThat(response.toLogString(linePrefix = "SMTP <<< ")).isEqualTo("SMTP <<< 535 5.7.8 [omitted]")
        assertThat(response.joinedText).isEqualTo("synthetic-auth-response recipient@example.invalid")
    }

    @Test
    fun `failure exception messages stay safe while explicit server details survive`() {
        val exception = NegativeSmtpReplyException(550, "recipient@example.invalid")

        assertThat(exception.message).isEqualTo("Negative SMTP reply: 550")
        assertThat(exception.replyText).isEqualTo("recipient@example.invalid")
    }
}
