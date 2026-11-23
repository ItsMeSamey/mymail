package app.smallthings.email.feature.mail.message

import app.smallthings.email.piisafe.annotation.PiiSafe

/**
 * A conversation: a root message and the other messages in the same thread.
 *
 * @property root First message in the thread.
 * @property children The other messages in the thread, in chronological order.
 */
@PiiSafe.HasPii
data class MessageThread(
    val root: Message,
    val children: List<Message>,
)
