package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.backend.SmtpStatusBackend

internal data class SmtpResponse(
    val replyCode: Int,
    val enhancedStatusCode: EnhancedStatusCode?,
    val texts: List<String>,
) {
    val disposition = SmtpStatusBackend.reply(replyCode)
    val isNegativeResponse get() = disposition.negative

    val joinedText: String
        get() = texts.joinToString(separator = " ")

    fun toLogString(linePrefix: String): String = buildString {
        append(linePrefix)
        append(replyCode)
        appendIfNotNull(enhancedStatusCode, prefix = ' ')
        if (texts.isNotEmpty()) {
            append(" [omitted]")
        }
    }

    private fun StringBuilder.appendIfNotNull(enhancedStatusCode: EnhancedStatusCode?, prefix: Char) {
        if (enhancedStatusCode != null) {
            append(prefix)
            append(enhancedStatusCode.statusClass.codeClass)
            append('.')
            append(enhancedStatusCode.subject)
            append('.')
            append(enhancedStatusCode.detail)
        }
    }
}
