package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.backend.StorageBackend

private const val TAG = "DatabaseOperations"

internal class DatabaseOperations(
    private val lockableDatabase: LockableDatabase,
    private val storageFilesProvider: StorageFilesProvider,
) {
    fun getSize(): Long {
        val attachmentDirectory = storageFilesProvider.getAttachmentDirectory()

        return lockableDatabase.execute(false) {
            val attachmentFiles = attachmentDirectory.listFiles() ?: emptyArray()
            val attachmentsSize = attachmentFiles.asSequence()
                .filter { file -> file.exists() }
                .fold(initial = 0L) { accumulatedSize, file ->
                    accumulatedSize + file.length()
                }

            val databaseFile = storageFilesProvider.getDatabaseFile()
            val databaseSize = databaseFile.length()

            databaseSize + attachmentsSize
        }
    }

    fun compact() {
        Log.i(TAG, "Before compaction size = %d", getSize())

        lockableDatabase.execute(false) { database ->
            database.execSQL("VACUUM")
            database.execSQL(StorageBackend.schemaStatement(1)) // Optional parent index on explicit compaction.
        }

        Log.i(TAG, "After compaction size = %d", getSize())
    }
}
