package app.smallthings.email.legacy.mailstore.folder

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.legacy.mailstore.LocalStore

/** Uses the caller's SQLite transaction/thread; never dispatches to a different thread. */
internal object OutboxFolderStorage {
    fun getOrCreate(localStore: LocalStore, createIfMissing: Boolean): Long =
        localStore.database.execute(createIfMissing) { database ->
            ThreadHeaderBackend.prepare(database, createIfMissing)[0]
        }
}
