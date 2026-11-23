package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState

data class SaveMessageData(
    val message: Message,
    val subject: String?,
    val date: Long,
    val internalDate: Long,
    val downloadState: MessageDownloadState,
    val attachmentCount: Int,
    val previewResult: PreviewResult,
    val textForSearchIndex: String? = null,
    val encryptionType: String?,
)
