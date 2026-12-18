package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException

/**
 * Exception that is thrown when the server sends a negative reply (reply codes 4xx or 5xx).
 */
open class NegativeSmtpReplyException(
    val replyCode: Int,
    val replyText: String,
    val enhancedStatusCode: EnhancedStatusCode? = null,
) : DefiniteSubmissionFailureException(
    "Negative SMTP reply: $replyCode",
    SmtpStatusBackend.reply(replyCode).permanent,
)
