package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder
import app.smallthings.email.legacy.mail.internet.resolveAttachmentName

private const val FALLBACK_NAME = "noname"

/**
 * Extract a display name and the size from the headers of a message part.
 */
class BasicPartInfoExtractor {
    fun extractPartInfo(part: Part): BasicPartInfo {
        val contentDisposition = part.disposition?.let(MimeParameterDecoder::decode)

        return BasicPartInfo(
            displayName = part.resolveAttachmentName(contentDisposition) ?: part.mimeType.toDisplayName(),
            size = contentDisposition?.parameters?.get("size")?.toLongOrNull(),
        )
    }

    fun extractDisplayName(part: Part): String {
        return part.resolveAttachmentName() ?: part.mimeType.toDisplayName()
    }

    private fun String?.toDisplayName(): String {
        val extension = this?.let { mimeType -> MimeTypeUtil.getExtensionByMimeType(mimeType) }
        return if (extension.isNullOrEmpty()) FALLBACK_NAME else "$FALLBACK_NAME.$extension"
    }
}

data class BasicPartInfo(
    val displayName: String,
    val size: Long?,
)
