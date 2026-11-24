package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.core.common.exception.MessagingException

/**
 * Exception that is thrown when the server sends a negative reply (reply codes 4xx or 5xx).
 */
open class NegativeSmtpReplyException(
    val replyCode: Int,
    val replyText: String,
    val enhancedStatusCode: EnhancedStatusCode? = null,
) : MessagingException(
    "Negative SMTP reply: $replyCode",
    isPermanentSmtpError(replyCode),
)

private fun isPermanentSmtpError(replyCode: Int): Boolean {
    return replyCode in 500..599
}
