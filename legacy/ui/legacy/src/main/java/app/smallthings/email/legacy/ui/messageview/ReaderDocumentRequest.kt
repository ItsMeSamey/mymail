package app.smallthings.email.legacy.ui.messageview

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo

internal val AttachmentViewInfo.hasReaderActions: Boolean
    get() = !isUnavailable && internalUri != Uri.EMPTY

internal val AttachmentViewInfo.canSaveToReaderDirectory: Boolean
    get() = !inlineAttachment && hasReaderActions

@ConsistentCopyVisibility
internal data class ReaderDocumentRequest private constructor(
    private val sourceMessage: String,
    private val kind: Kind,
    private val attachmentUri: Uri? = null,
    private val selectedAttachment: AttachmentViewInfo? = null,
    private val destination: Uri? = null,
) {
    private enum class Kind { EXPORT_MESSAGE, SAVE_ATTACHMENT, SAVE_ATTACHMENTS_TO_DIRECTORY }

    fun withDestination(uri: Uri) = copy(destination = uri)

    fun resolve(
        messageReference: MessageReference,
        messageInfo: MessageViewInfo?,
        loadFailed: Boolean,
    ): Resolution {
        val target = destination ?: return Resolution.Waiting
        if (sourceMessage != messageReference.toIdentityString()) return Resolution.Unavailable
        if (kind == Kind.EXPORT_MESSAGE) return Resolution.ExportMessage(target)
        if (loadFailed) return Resolution.Unavailable
        if (messageInfo == null) return Resolution.Waiting

        if (kind == Kind.SAVE_ATTACHMENTS_TO_DIRECTORY) {
            val attachments = messageInfo.attachments.orEmpty().filter { it.canSaveToReaderDirectory }
            return if (attachments.isEmpty()) Resolution.Unavailable else Resolution.SaveAttachments(attachments, target)
        }

        val candidates = (messageInfo.attachments.orEmpty() + messageInfo.extraAttachments.orEmpty())
            .filter { it.internalUri == attachmentUri }
        val attachment = candidates.firstOrNull { it === selectedAttachment } ?: candidates.singleOrNull()
        return if (attachment?.hasReaderActions == true) {
            Resolution.SaveAttachment(attachment, target)
        } else {
            Resolution.Unavailable
        }
    }

    fun toBundle(): Bundle = Bundle().apply {
        putString("message", sourceMessage)
        putString("kind", kind.name)
        putString("attachmentUri", attachmentUri?.toString())
        putString("destination", destination?.toString())
    }

    sealed interface Resolution {
        data object Waiting : Resolution
        data object Unavailable : Resolution
        data class SaveAttachments(val attachments: List<AttachmentViewInfo>, val directory: Uri) : Resolution
        data class ExportMessage(val destination: Uri) : Resolution
        data class SaveAttachment(val attachment: AttachmentViewInfo, val destination: Uri) : Resolution
    }

    companion object {
        fun exportMessage(messageReference: MessageReference) =
            ReaderDocumentRequest(messageReference.toIdentityString(), Kind.EXPORT_MESSAGE)

        fun saveAttachmentsToDirectory(messageReference: MessageReference) =
            ReaderDocumentRequest(messageReference.toIdentityString(), Kind.SAVE_ATTACHMENTS_TO_DIRECTORY)

        fun saveAttachment(messageReference: MessageReference, attachment: AttachmentViewInfo) =
            ReaderDocumentRequest(
                messageReference.toIdentityString(), Kind.SAVE_ATTACHMENT, attachment.internalUri, attachment,
            )

        fun fromBundle(state: Bundle): ReaderDocumentRequest? {
            val message = state.getString("message") ?: return null
            val kind = Kind.entries.firstOrNull { it.name == state.getString("kind") } ?: return null
            val attachmentUri = state.getString("attachmentUri").contentUri()
            if (kind == Kind.SAVE_ATTACHMENT && attachmentUri == null) return null
            val destination = state.getString("destination").contentUri()
            return ReaderDocumentRequest(message, kind, attachmentUri, destination = destination)
        }

        private fun String?.contentUri(): Uri? = this?.let(Uri::parse)
            ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }
}
