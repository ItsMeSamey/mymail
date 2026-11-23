package app.smallthings.email.legacy.storage.notifications

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.notification.NotificationStore
import app.smallthings.email.legacy.notification.NotificationStoreOperation

class LegacyMailNotificationStore(private val lockableDatabase: LockableDatabase) : NotificationStore {
    override fun persistNotificationChanges(operations: List<NotificationStoreOperation>) {
        lockableDatabase.execute(true) { db ->
            for (operation in operations) {
                when (operation) {
                    is NotificationStoreOperation.Add -> {
                        addNotification(db, operation.messageReference, operation.notificationId, operation.timestamp)
                    }
                    is NotificationStoreOperation.ChangeToActive -> {
                        setNotificationId(db, operation.messageReference, operation.notificationId)
                    }
                    is NotificationStoreOperation.ChangeToInactive -> {
                        clearNotificationId(db, operation.messageReference)
                    }
                    is NotificationStoreOperation.Remove -> {
                        removeNotification(db, operation.messageReference)
                    }
                }
            }
        }
    }

    override fun clearNotifications() {
        lockableDatabase.execute<Unit>(false) { db ->
            db.delete("notifications", null, null)
        }
    }

    private fun addNotification(
        database: SQLiteDatabase,
        messageReference: MessageReference,
        notificationId: Int,
        timestamp: Long,
    ) {
        database.execSQL(
            "INSERT INTO notifications(message_id, notification_id, timestamp) " +
                "SELECT id, ?, ? FROM messages WHERE folder_id = ? AND uid = ?",
            arrayOf<Any>(notificationId, timestamp, messageReference.folderId, messageReference.uid),
        )
    }

    private fun setNotificationId(database: SQLiteDatabase, messageReference: MessageReference, notificationId: Int) {
        database.execSQL(
            "UPDATE notifications SET notification_id = ? WHERE message_id IN " +
                "(SELECT id FROM messages WHERE folder_id = ? AND uid = ?)",
            arrayOf<Any>(notificationId, messageReference.folderId, messageReference.uid),
        )
    }

    private fun clearNotificationId(database: SQLiteDatabase, messageReference: MessageReference) {
        database.execSQL(
            "UPDATE notifications SET notification_id = NULL WHERE message_id IN " +
                "(SELECT id FROM messages WHERE folder_id = ? AND uid = ?)",
            arrayOf<Any>(messageReference.folderId, messageReference.uid),
        )
    }

    private fun removeNotification(database: SQLiteDatabase, messageReference: MessageReference) {
        database.execSQL(
            "DELETE FROM notifications WHERE message_id IN (SELECT id FROM messages WHERE folder_id = ? AND uid = ?)",
            arrayOf<Any>(messageReference.folderId, messageReference.uid),
        )
    }
}
