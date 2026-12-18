package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.legacy.mailstore.LockableDatabase

internal class UpdateMessageOperations(
    private val lockableDatabase: LockableDatabase,
    private val account: String,
) {
    fun clearNewMessageState() {
        lockableDatabase.execute<Unit>(true) { db ->
            check(ThreadHeaderBackend.notification(db, account, 5, true) == 2)
        }
    }
}
