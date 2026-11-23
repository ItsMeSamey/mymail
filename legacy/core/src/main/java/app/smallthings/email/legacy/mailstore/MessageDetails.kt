package app.smallthings.email.legacy.mailstore

import app.smallthings.email.legacy.mail.Address
import java.util.Date

data class MessageDetails(
    val date: MessageDate,
    val from: List<Address>,
    val sender: Address?,
    val replyTo: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val bcc: List<Address>,
)

sealed interface MessageDate {
    data class ValidDate(val date: Date) : MessageDate

    data class InvalidDate(val dateHeader: String) : MessageDate

    object MissingDate : MessageDate
}
