package app.smallthings.email.legacy.mail

import app.smallthings.email.core.common.exception.MessagingException

/** A transport failure for which it is known that the message was not accepted. */
open class DefiniteSubmissionFailureException(
    message: String,
    isPermanentFailure: Boolean,
) : MessagingException(message, isPermanentFailure)
