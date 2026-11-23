package app.smallthings.email.legacy.mail

import app.smallthings.email.core.common.exception.MessagingException

class AuthenticationFailedException @JvmOverloads constructor(
    message: String,
    throwable: Throwable? = null,
    val messageFromServer: String? = null,
) : MessagingException(message, throwable) {
    val isMessageFromServerAvailable = messageFromServer != null
}
