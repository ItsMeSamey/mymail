package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.message.extractors.AttachmentCounter
import app.smallthings.email.legacy.message.extractors.MessageFulltextCreator
import app.smallthings.email.legacy.message.extractors.MessagePreviewCreator
import java.io.File

interface StorageFilesProvider {
    /**
     * Returns the file that should be used for the message store database.
     */
    fun getDatabaseFile(): File
    fun getDatabaseFileForReading(): File = getDatabaseFile()

    /**
     * Returns the directory under which to store attachments.
     */
    fun getAttachmentDirectory(): File
}

/** Android supplies paths without creating directories. Decorators use their own public path getters. */
internal interface InspectableStorageFiles : StorageFilesProvider {
    fun getAttachmentDirectoryForReading(): File
}

internal fun StorageFilesProvider.databaseForInspection(): File =
    if (this is InspectableStorageFiles) getDatabaseFileForReading() else getDatabaseFile()

internal fun StorageFilesProvider.attachmentsForInspection(): File =
    if (this is InspectableStorageFiles) getAttachmentDirectoryForReading() else getAttachmentDirectory()

class SaveMessageDataCreator(
    private val encryptionExtractor: EncryptionExtractor,
    private val messagePreviewCreator: MessagePreviewCreator,
    private val messageFulltextCreator: MessageFulltextCreator,
    private val attachmentCounter: AttachmentCounter,
) {
    fun createSaveMessageData(
        message: Message,
        downloadState: MessageDownloadState,
        subject: String? = null,
    ): SaveMessageData {
        val now = System.currentTimeMillis()
        val date = message.sentDate?.time ?: now
        val internalDate = message.internalDate?.time ?: now
        val displaySubject = subject ?: message.subject

        val encryptionResult = encryptionExtractor.extractEncryption(message)
        return if (encryptionResult != null) {
            SaveMessageData(
                message = message,
                subject = displaySubject,
                date = date,
                internalDate = internalDate,
                downloadState = downloadState,
                attachmentCount = encryptionResult.attachmentCount,
                previewResult = encryptionResult.previewResult,
                textForSearchIndex = encryptionResult.textForSearchIndex,
                encryptionType = encryptionResult.encryptionType,
            )
        } else {
            SaveMessageData(
                message = message,
                subject = displaySubject,
                date = date,
                internalDate = internalDate,
                downloadState = downloadState,
                attachmentCount = attachmentCounter.getAttachmentCount(message),
                previewResult = messagePreviewCreator.createPreview(message),
                textForSearchIndex = messageFulltextCreator.createFulltext(message),
                encryptionType = null,
            )
        }
    }
}
