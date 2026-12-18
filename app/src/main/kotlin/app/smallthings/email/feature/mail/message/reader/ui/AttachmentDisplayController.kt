package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.mailstore.AttachmentViewInfo

interface AttachmentDisplayController {
    fun showAttachmentLoadingDialog(attachment: AttachmentViewInfo, onCancel: () -> Unit): DownloadProgress
    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo)

    interface DownloadProgress : AutoCloseable {
        fun update(bytes: Int)
    }
}
