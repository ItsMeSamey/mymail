package app.smallthings.email.feature.mail.message.export

import com.eygraber.uri.Uri
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import net.thunderbird.components.core.outcome.Outcome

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

/**
 * Error type for message export failures.
 *
 * Keep this minimal and format-agnostic. Additional cases can be added later if needed.
 */
sealed interface MessageExportError {
    /** Source or destination couldn't be opened or accessed. */
    data class Unavailable(val uri: Uri, val message: String? = null) : MessageExportError

    /** Generic I/O error while copying/exporting. */
    data class Io(val message: String? = null) : MessageExportError

    /** Fallback when the error type can't be determined. */
    data class Unknown(val message: String? = null) : MessageExportError
}

/**
 * Result type for message export using the shared Outcome abstraction.
 *
 * Success carries Unit. Failure carries an [MessageExportError].
 */
typealias MessageExportResult = Outcome<Unit, MessageExportError>

/**
 * API for exporting messages in a format-agnostic way, decoupled from platform specifics.
 *
 * The exporter operates on URIs so the UI/platform can select a source and destination.
 * Implementations handle the I/O using platform-provided file system access.
 */
interface MessageExporter {
    /**
     * Export a message from the given source URI to the destination URI.
     *
     * @param sourceUri Uri of the source message
     * @param destinationUri Uri of the destination for the exported message
     * @return [MessageExportResult] indicating success or failure of the export operation
     */
    suspend fun export(
        sourceUri: Uri,
        destinationUri: Uri,
    ): MessageExportResult
}

/**
 * Responsible for suggesting filesystem-friendly file names for exported messages.
 */
interface MessageFileNameSuggester {
    /**
     * Suggest a filename using a subject and (local) date & time, plus a required file extension.
     *
     * @param subject Subject to include in the file name. Callers should pass a reasonable default if the message has no subject.
     * @param sentDateTime (local) date & time to include as a prefix in the file name.
     * @param extension File extension without the leading dot, e.g., "eml".
     */
    fun suggestFileName(subject: String, sentDateTime: LocalDateTime, extension: String): String
}
