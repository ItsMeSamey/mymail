package app.smallthings.email.feature.mail.message.list.ui.state

/** Text, address and thread data retained by the Inbox row alongside its NativeInboxRow input flags. */
data class MessageItemUi(
    val flags: Int,
    val senders: ComposedAddressUi,
    val subject: String,
    val excerpt: String,
    val formattedReceivedAt: String,
    val threadCount: Int = 0,
) {
    internal fun has(flag: Int): Boolean = flags and flag != 0
}
