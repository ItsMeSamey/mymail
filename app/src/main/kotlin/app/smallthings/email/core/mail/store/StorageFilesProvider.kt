package app.smallthings.email.legacy.mailstore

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
