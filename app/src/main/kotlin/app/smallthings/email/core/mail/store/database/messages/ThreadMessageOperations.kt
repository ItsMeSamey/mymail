package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.mail.Message

internal data class ThreadHeaders(
    val messageIdHeader: String?,
    val inReplyToHeader: String?,
    val referencesHeader: String?,
)

internal fun Message.toThreadHeaders(): ThreadHeaders {
    return ThreadHeaders(
        messageIdHeader = messageId,
        inReplyToHeader = getHeader("In-Reply-To").firstOrNull(),
        referencesHeader = getHeader("References").firstOrNull(),
    )
}
