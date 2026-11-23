package app.smallthings.email.legacy.message.extractors

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.core.common.exception.MessagingException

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
