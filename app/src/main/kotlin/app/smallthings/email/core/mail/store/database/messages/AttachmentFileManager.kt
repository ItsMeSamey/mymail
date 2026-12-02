package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.helper.FileHelper
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import java.io.File
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.core.preference.GeneralSettingsManager

private const val TAG = "AttachmentFileManager"

internal class AttachmentFileManager(
    private val storageFilesProvider: StorageFilesProvider,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun deleteFile(messagePartId: Long) {
        val file = getAttachmentFile(messagePartId)
        if (file.exists() && !file.delete() && generalSettingsManager.getConfig().debugging.isDebugLoggingEnabled) {
            Log.w(TAG, "Couldn't delete retired attachment file")
        }
    }

    fun moveTemporaryFile(temporaryFile: File, messagePartId: Long) {
        val destinationFile = getAttachmentFile(messagePartId)
        FileHelper.renameOrMoveByCopying(temporaryFile, destinationFile)
    }

    fun copyFile(sourceMessagePartId: Long, destinationMessagePartId: Long) {
        val sourceFile = getAttachmentFile(sourceMessagePartId)
        val destinationFile = getAttachmentFile(destinationMessagePartId)
        sourceFile.copyTo(destinationFile, overwrite = true)
    }

    fun getAttachmentFile(messagePartId: Long): File {
        val attachmentDirectory = storageFilesProvider.getAttachmentDirectory()
        return File(attachmentDirectory, messagePartId.toString())
    }
}
