package app.smallthings.email.feature.mail.message.list.ui.state

/** Text, address and thread data retained by the Inbox row. */
data class MessageItemUi(
    val senders: ComposedAddressUi,
    val subject: String,
    val excerpt: String,
    val formattedReceivedAt: String,
    val threadCount: Int = 0,
)
