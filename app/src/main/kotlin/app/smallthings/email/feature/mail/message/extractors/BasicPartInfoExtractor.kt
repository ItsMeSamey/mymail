package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder

/**
 * Extract a display name and the size from the headers of a message part.
 */
class BasicPartInfoExtractor {
    fun extractPartInfo(part: Part): BasicPartInfo = MimeParameterDecoder.attachmentBasic(part)

    fun extractDisplayName(part: Part): String = checkNotNull(MimeParameterDecoder.attachmentName(part, display = true))
}

data class BasicPartInfo(
    val displayName: String,
    val size: Long?,
)
