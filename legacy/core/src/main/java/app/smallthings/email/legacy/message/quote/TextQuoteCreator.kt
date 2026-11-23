package app.smallthings.email.legacy.message.quote

import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.core.android.account.QuoteStyle

class TextQuoteCreator(
    private val quoteDateFormatter: QuoteDateFormatter,
    private val resourceProvider: CoreResourceProvider,
) {
    private val prefixInsertionRegex = Regex("(?m)^")

    fun quoteOriginalTextMessage(
        originalMessage: Message,
        messageBody: String?,
        quoteStyle: QuoteStyle,
        prefix: String,
        hideTimeZone: Boolean,
    ): String {
        val body = messageBody ?: ""
        return when (quoteStyle) {
            QuoteStyle.PREFIX -> prefixQuoteText(body, originalMessage, prefix, hideTimeZone)
            QuoteStyle.HEADER -> headerQuoteText(body, originalMessage, hideTimeZone)
        }
    }

    private fun prefixQuoteText(
        body: String,
        originalMessage: Message,
        prefix: String,
        hideTimeZone: Boolean,
    ): String {
        val sentDate = quoteDateFormatter.format(originalMessage.sentDate, hideTimeZone)
        val sender = Address.toString(originalMessage.from)

        return buildString {
            val replyHeader = if (sentDate.isEmpty()) {
                resourceProvider.replyHeader(sender)
            } else {
                resourceProvider.replyHeader(sender, sentDate)
            }
            append(replyHeader)
            append(CRLF)

            val escapedPrefix = Regex.escapeReplacement(prefix)
            val prefixedText = body.replace(prefixInsertionRegex, escapedPrefix)

            append(prefixedText)
        }
    }

    private fun headerQuoteText(body: String, originalMessage: Message, hideTimeZone: Boolean): String {
        val sentDate = quoteDateFormatter.format(originalMessage.sentDate, hideTimeZone)

        return buildString {
            append(CRLF)
            append(resourceProvider.messageHeaderSeparator())
            append(CRLF)

            originalMessage.from.displayString()?.let { fromAddresses ->
                append(resourceProvider.messageHeaderFrom())
                append(" ")
                append(fromAddresses)
                append(CRLF)
            }

            if (sentDate.isNotEmpty()) {
                append(resourceProvider.messageHeaderDate())
                append(" ")
                append(sentDate)
                append(CRLF)
            }

            originalMessage.getRecipients(RecipientType.TO).displayString()?.let { toAddresses ->
                append(resourceProvider.messageHeaderTo())
                append(" ")
                append(toAddresses)
                append(CRLF)
            }

            originalMessage.getRecipients(RecipientType.CC).displayString()?.let { ccAddresses ->
                append(resourceProvider.messageHeaderCc())
                append(" ")
                append(ccAddresses)
                append(CRLF)
            }

            originalMessage.subject?.let { subject ->
                append(resourceProvider.messageHeaderSubject())
                append(" ")
                append(subject)
                append(CRLF)
            }

            append(CRLF)
            append(body)
        }
    }

    private fun Array<Address>.displayString() = Address.toString(this).let { it.ifEmpty { null } }

    companion object {
        private const val CRLF = "\r\n"
    }
}
