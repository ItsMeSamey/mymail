package app.smallthings.email.feature.mail.message.reader.api.domain

/** Reader actions are independent of the platform renderer. */
enum class MessageReaderAction {
    Reply,
    ReplyAll,
}

data class ReplyActions(
    val defaultAction: ReplyAction?,
    val additionalActions: List<ReplyAction> = emptyList(),
)

enum class ReplyAction {
    REPLY,
    REPLY_ALL,
}
