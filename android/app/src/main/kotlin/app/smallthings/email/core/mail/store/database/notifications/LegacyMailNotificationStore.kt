package app.smallthings.email.legacy.storage.notifications

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.notification.NotificationPublication
import app.smallthings.email.legacy.notification.NotificationStore
import app.smallthings.email.legacy.notification.NotificationStoreOperation
import app.smallthings.email.legacy.notification.NotificationStoreProvider
import app.smallthings.email.legacy.notification.RemovalPlan

internal class LegacyMailNotificationStore(
    private val accountId: AccountId,
    private val lockableDatabase: LockableDatabase,
    private val changed: () -> Unit,
) : NotificationStore {
    private class Rejected : RuntimeException()

    override fun persistRemoval(updateNewMessageState: Boolean, plan: RemovalPlan) = write { db ->
        val operations = plan { ref, stamp ->
            if (ref.accountId != accountId) throw Rejected()
            when (ThreadHeaderBackend.notification(db, accountId.toString(), 6, false, ref.folderId, ref.uid, null, stamp)) {
                1 -> false
                3 -> true
                else -> throw Rejected()
            }
        }
        applyBatch(db, operations, updateNewMessageState)
    }

    override fun persistNotificationChanges(
        operations: List<NotificationStoreOperation>,
        updateNewMessageState: Boolean,
    ): Boolean {
        val batch = operations.toList()
        if (batch.any { it.messageReference.accountId != accountId }) return false
        if (batch.isEmpty()) return true
        return write { db -> applyBatch(db, batch, updateNewMessageState) }
    }

    private fun applyBatch(db: SQLiteDatabase, batch: List<NotificationStoreOperation>, updateNewMessageState: Boolean): Boolean {
        var publish = false
        for (operation in batch) {
            val ref = operation.messageReference
            if (ref.accountId != accountId) throw Rejected()
            val mode = when (operation) {
                is NotificationStoreOperation.Add -> 0
                is NotificationStoreOperation.Remove -> if (operation.stale) 7 else 1
                is NotificationStoreOperation.ChangeToInactive -> 2
                is NotificationStoreOperation.ChangeToActive -> 3
            }
            val result = ThreadHeaderBackend.notification(
                db, accountId.toString(), mode, updateNewMessageState,
                ref.folderId, ref.uid, operation.notificationId, operation.timestamp,
            )
            when (result) {
                1 -> Unit
                2 -> publish = true
                else -> throw Rejected()
            }
        }
        return publish
    }

    override fun clearNotifications(clearNewMessageState: Boolean) = write { db ->
        when (ThreadHeaderBackend.notification(db, accountId.toString(), 4, clearNewMessageState)) {
            1 -> false
            2 -> true
            else -> throw Rejected()
        }
    }

    private fun write(block: (SQLiteDatabase) -> Boolean): Boolean {
        // A nested execute(true) joins the outer transaction. Never publish
        // before its commit, nor begin a child inside an unmanaged transaction.
        if (lockableDatabase.isInTransactionOnCurrentThread) return false
        val publish = try {
            lockableDatabase.execute(false) { db ->
                if (db.inTransaction()) throw Rejected()
                lockableDatabase.execute(true) { writer ->
                    check(writer === db && writer.inTransaction())
                    block(writer)
                }
            }
        } catch (_: Rejected) {
            return false
        }
        if (publish) NotificationPublication.committed(changed)
        return true
    }
}

class LegacyMailNotificationStoreProvider(private val localStoreProvider: LocalStoreProvider) : NotificationStoreProvider {
    override fun getNotificationStore(accountId: AccountId): NotificationStore {
        val localStore = localStoreProvider.getInstance(accountId)
        check(localStore.accountId == accountId)
        return LegacyMailNotificationStore(accountId, localStore.database, localStore::notifyChange)
    }
}
