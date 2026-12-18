package app.smallthings.email.legacy.ui.messageview

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import java.security.MessageDigest
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo

@ConsistentCopyVisibility
internal data class ReaderDocumentRequest private constructor(
    private val sourceMessage: String,
    private val kind: Kind,
    private val attachmentUri: Uri? = null,
    private val selectedAttachment: AttachmentViewInfo? = null,
    private val destination: Uri? = null,
    private val bulkSelection: String? = null,
) {
    private enum class Kind(val slot: Int) {
        EXPORT_MESSAGE(0), SAVE_ATTACHMENT(1), SAVE_ATTACHMENTS_TO_DIRECTORY(2),
    }

    fun withDestination(uri: Uri) = copy(destination = uri)

    fun resolve(
        messageReference: MessageReference,
        messageInfo: MessageViewInfo?,
        loadFailed: Boolean,
    ): Resolution {
        val target = destination ?: return Resolution.Waiting
        if (sourceMessage != messageReference.toIdentityString()) return Resolution.Unavailable
        // The plan may request a check, never turn one type of picker grant into another.
        when (NativeMessageCapability.picker(kind.slot, loadFailed, bulkSelection != null, messageInfo != null)) {
            1 -> return Resolution.Waiting
            2 -> return if (kind == Kind.EXPORT_MESSAGE) Resolution.ExportMessage(target) else Resolution.Unavailable
            3 -> if (kind != Kind.SAVE_ATTACHMENT || loadFailed) return Resolution.Unavailable
            4 -> {
                if (kind != Kind.SAVE_ATTACHMENTS_TO_DIRECTORY || loadFailed || messageInfo == null ||
                    bulkSelection == null) return Resolution.Unavailable
                val attachments = messageInfo.attachments.orEmpty().filter { it.canSaveToReaderDirectory }
                return if (selectionDigest(attachments) == bulkSelection) Resolution.SaveAttachments(attachments, target)
                    else Resolution.Unavailable
            }
            else -> return Resolution.Unavailable
        }

        messageInfo ?: return Resolution.Unavailable
        val ordinary = messageInfo.attachments.orEmpty()
        val extra = messageInfo.extraAttachments.orEmpty()
        val facts = ByteArray(Math.addExact(ordinary.size, extra.size))
        var offset = 0
        fun collect(parts: List<AttachmentViewInfo>) {
            for (candidate in parts) facts[offset++] = when {
                candidate.internalUri != attachmentUri -> 0
                candidate === selectedAttachment -> 2
                else -> 1
            }.toByte()
        }
        collect(ordinary)
        collect(extra)
        val index = NativeMessageCapability.selectedPart(facts)
        if (index !in facts.indices) return Resolution.Unavailable
        val attachment = if (index < ordinary.size) ordinary[index] else extra[index - ordinary.size]
        return if (attachment.hasReaderActions) {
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
        if (bulkSelection != null) putString("bulkSelectionV1", bulkSelection)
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

        fun saveAttachmentsToDirectory(
            messageReference: MessageReference,
            attachments: List<AttachmentViewInfo>,
        ): ReaderDocumentRequest? {
            val selection = selectionDigest(attachments) ?: return null
            return ReaderDocumentRequest(messageReference.toIdentityString(), Kind.SAVE_ATTACHMENTS_TO_DIRECTORY,
                bulkSelection = selection)
        }

        // A fixed-size saved state even when the message contains many parts. The provider URI identifies
        // the part, and its name and MIME type determine the file offered to the destination provider.
        private fun selectionDigest(attachments: List<AttachmentViewInfo>): String? {
            if (attachments.isEmpty()) return null
            val fields = arrayOfNulls<String>(Math.multiplyExact(attachments.size, 3))
            for ((i, part) in attachments.withIndex()) {
                if (!part.canSaveToReaderDirectory || part.internalUri.scheme != ContentResolver.SCHEME_CONTENT) return null
                fields[3 * i] = part.internalUri.toString()
                fields[3 * i + 1] = part.displayName
                fields[3 * i + 2] = part.mimeType
            }
            val bytes = NativeMessageCapability.directorySelection(fields) ?: return null
            return MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        }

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
            return ReaderDocumentRequest(message, kind, attachmentUri, destination = destination,
                bulkSelection = state.getString("bulkSelectionV1"))
        }

        private fun String?.contentUri(): Uri? = this?.let(Uri::parse)
            ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }
}
