package app.smallthings.email.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.toDatabaseFolderType

/** Uses the caller's SQLite transaction/thread; never dispatches to a different thread. */
internal object OutboxFolderStorage {
    fun getOrCreate(localStore: LocalStore, createIfMissing: Boolean): Long =
        localStore.database.execute(createIfMissing) { database ->
            val existing = database.rawQuery(
                "SELECT id FROM folders WHERE type = ?",
                arrayOf(FolderType.OUTBOX.toDatabaseFolderType()),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }
            if (existing != -1L || !createIfMissing) {
                existing
            } else {
                localStore.createLocalFolder("Outbox", FolderType.OUTBOX, 100, MoreMessages.UNKNOWN).also { id ->
                    check(id > 0) { "Outbox folder could not be created" }
                }
            }
        }
}
