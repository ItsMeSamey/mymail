package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.LocalPart

class DefaultAttachmentLoadingController(
    private val messagingController: MessagingController,
) : AttachmentLoadingController {
    override fun isStoredPartMissing(part: Part?): Boolean =
        part is LocalPart && messagingController.isStoredAttachmentMissing(part)

    override fun loadAttachment(part: Part?, listener: MessagingListener) {
        val localPart = part as LocalPart
        val accountId = localPart.accountId
        val message = localPart.message
        messagingController.loadAttachment(accountId, message, part, listener)
    }
}
