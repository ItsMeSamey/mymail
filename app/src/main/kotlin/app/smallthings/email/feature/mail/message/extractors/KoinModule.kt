package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.message.html.HtmlConverter
import org.koin.dsl.module

val extractorModule = module {
    single { AttachmentInfoExtractor(get()) }
    single { TextPartFinder() }
    single { BasicPartInfoExtractor() }
}

class AttachmentCounter {
    @Throws(MessagingException::class)
    fun getAttachmentCount(message: Message): Int {
        val attachmentParts = ArrayList<Part>()
        MessageExtractor.findViewablesAndAttachments(
            message,
            null,
            attachmentParts,
        )

        return attachmentParts.size
    }

    companion object {
        fun newInstance() = AttachmentCounter()
    }
}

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

class MessageFulltextCreator private constructor(private val textPartFinder: TextPartFinder) {
    fun createFulltext(message: Message): String? {
        val textPart = textPartFinder.findFirstTextPart(message)
        if (textPart == null || hasEmptyBody(textPart)) {
            return null
        }

        val text = MessageExtractor.getTextFromPart(textPart, MAX_CHARACTERS_CHECKED_FOR_FTS)
        val mimeType = textPart.mimeType
        return if (!MimeUtility.isSameMimeType(mimeType, "text/html")) {
            text
        } else {
            HtmlConverter.htmlToText(text)
        }
    }

    private fun hasEmptyBody(textPart: Part) = textPart.getBody() == null

    companion object {
        private const val MAX_CHARACTERS_CHECKED_FOR_FTS = 200 * 1024L

        fun newInstance() = MessageFulltextCreator(TextPartFinder())
    }
}
