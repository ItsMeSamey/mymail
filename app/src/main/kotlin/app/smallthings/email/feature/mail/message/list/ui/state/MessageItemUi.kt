package app.smallthings.email.feature.mail.message.list.ui.state

import androidx.annotation.ColorInt

/** Platform text and image payload; the Rust row projection owns presentation roles. */
data class MessageItemUi(
    val sender: CharSequence,
    val subject: String,
    val excerpt: String,
    val formattedReceivedAt: String,
    val threadCount: Int = 0,
    val avatar: Avatar? = null,
    @ColorInt val contactColor: Int? = null,
)
