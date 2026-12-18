package app.smallthings.email.feature.mail.message.export

import java.util.Locale
import kotlinx.datetime.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.datetime.toJavaLocalDateTime

/**
 * Default, format-agnostic implementation for [MessageFileNameSuggester].
 */
class DefaultMessageFileNameSuggester : MessageFileNameSuggester {
    override fun suggestFileName(subject: String, sentDateTime: LocalDateTime, extension: String): String {
        val normalizedSubject = subject.trim()
            .lowercase()
            .replace(nonAlphanumericRegex, "-")
            .replace(consecutiveDashesRegex, "-")
            .trim('-')
            .ifEmpty { "message" }

        return "${fileNameDateFormat.format(sentDateTime.toJavaLocalDateTime())}_$normalizedSubject.$extension"
    }

    private companion object {
        val fileNameDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm", Locale.ROOT)

        val nonAlphanumericRegex = Regex("[^a-z0-9-]+")
        val consecutiveDashesRegex = Regex("-+")
    }
}
