package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.legacy.mail.Part

interface AttachmentLoadingController {
    fun isStoredPartMissing(part: Part?): Boolean = false


    fun loadAttachment(
        part: Part?,
        listener: MessagingListener
    )
}
