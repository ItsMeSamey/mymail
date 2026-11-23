package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.mailstore.AttachmentViewInfo

interface AttachmentDisplayController {
    fun showAttachmentLoadingDialog()
    fun hideAttachmentLoadingDialogOnMainThread()
    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo)
}
