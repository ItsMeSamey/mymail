package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot
import app.smallthings.email.compat.legacy.mailstore.FolderSettingWrite
import android.content.ContentValues
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.toDatabaseFolderType
import app.smallthings.email.feature.mail.folder.api.FolderDetails

internal class UpdateFolderOperations(private val lockableDatabase: LockableDatabase) {
    fun changeFolder(folderServerId: String, name: String, type: FolderType) {
        lockableDatabase.execute(false) { db ->
            val values = ContentValues().apply {
                put("name", name.replace("\\[(Gmail|Google Mail)]/".toRegex(), ""))
                put("type", type.toDatabaseFolderType())
            }

            db.update("folders", values, "server_id = ?", arrayOf(folderServerId))
        }
    }

    fun updateFolderSettings(folderDetails: FolderDetails) {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put("top_group", folderDetails.isInTopGroup)
                put("sync_enabled", folderDetails.isSyncEnabled)
                put("visible", folderDetails.isVisible)
                put("notifications_enabled", folderDetails.isNotificationsEnabled)
                put("push_enabled", folderDetails.isPushEnabled)
            }

            db.update("folders", contentValues, "id = ?", arrayOf(folderDetails.folder.id.toString()))
        }
    }

    fun folderSettingSnapshot(folderId: Long): FolderSettingSnapshot? = lockableDatabase.execute(false) { db ->
        db.rawQuery(
            "SELECT revision, local_only, visible, top_group, sync_enabled, push_enabled, notifications_enabled " +
                "FROM folders JOIN folder_setting_revisions ON folder_setting_revisions.folder_id = folders.id WHERE folders.id = ?",
            arrayOf(folderId.toString()),
        ).use { row ->
            if (!row.moveToFirst()) return@execute null
            val localOnly = row.getInt(1) != 0
            val values = buildMap {
                put(FolderSetting.VISIBLE, row.getInt(2) != 0)
                put(FolderSetting.IN_TOP_GROUP, row.getInt(3) != 0)
                if (!localOnly) {
                    put(FolderSetting.SYNC, row.getInt(4) != 0)
                    put(FolderSetting.PUSH, row.getInt(5) != 0)
                    put(FolderSetting.NOTIFICATIONS, row.getInt(6) != 0)
                }
            }
            FolderSettingSnapshot(row.getString(0), values)
        }
    }

    fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? {
        // ListenableMessageStore publishes on return; this operation owns the transaction it reports.
        check(!lockableDatabase.execute(false) { it.inTransaction() })
        return lockableDatabase.execute(true) {
            val current = folderSettingSnapshot(folderId) ?: return@execute null
            if (current.revision != revision || setting !in current.values) return@execute null
            admit()
            if (current.values.getValue(setting) == value) return@execute FolderSettingWrite(current, false)
            when (setting) {
                FolderSetting.VISIBLE -> setVisible(folderId, value)
                FolderSetting.IN_TOP_GROUP -> setInTopGroup(folderId, value)
                FolderSetting.SYNC -> setSyncEnabled(folderId, value)
                FolderSetting.PUSH -> setPushEnabled(folderId, value)
                FolderSetting.NOTIFICATIONS -> setNotificationsEnabled(folderId, value)
            }
            val updated = checkNotNull(folderSettingSnapshot(folderId))
            check(updated.revision != revision && updated.values[setting] == value)
            FolderSettingWrite(updated, true)
        }
    }

    fun setVisible(folderId: Long, visible: Boolean) {
        setBoolean(folderId = folderId, columnName = "visible", value = visible)
    }

    fun setInTopGroup(folderId: Long, inTopGroup: Boolean) {
        setBoolean(folderId = folderId, columnName = "top_group", value = inTopGroup)
    }

    fun setSyncEnabled(folderId: Long, enable: Boolean) {
        setBoolean(folderId = folderId, columnName = "sync_enabled", value = enable)
    }

    fun setPushEnabled(folderId: Long, enable: Boolean) {
        setBoolean(folderId = folderId, columnName = "push_enabled", value = enable)
    }

    fun setNotificationsEnabled(folderId: Long, enable: Boolean) {
        setBoolean(folderId, columnName = "notifications_enabled", value = enable)
    }

    fun setMoreMessages(folderId: Long, moreMessages: MoreMessages) {
        setString(folderId = folderId, columnName = "more_messages", value = moreMessages.databaseName)
    }

    fun setLastChecked(folderId: Long, timestamp: Long) {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put("last_updated", timestamp)
            }

            db.update("folders", contentValues, "id = ?", arrayOf(folderId.toString()))
        }
    }

    fun setStatus(folderId: Long, status: String?) {
        setString(folderId = folderId, columnName = "status", value = status)
    }

    fun setVisibleLimit(folderId: Long, visibleLimit: Int) {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put("visible_limit", visibleLimit)
            }

            db.update("folders", contentValues, "id = ?", arrayOf(folderId.toString()))
        }
    }

    fun setPushDisabled() {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put("push_enabled", false)
            }

            db.update("folders", contentValues, null, null)
        }
    }

    private fun setString(folderId: Long, columnName: String, value: String?) {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                if (value == null) {
                    putNull(columnName)
                } else {
                    put(columnName, value)
                }
            }

            db.update("folders", contentValues, "id = ?", arrayOf(folderId.toString()))
        }
    }

    private fun setBoolean(folderId: Long, columnName: String, value: Boolean) {
        lockableDatabase.execute(false) { db ->
            val contentValues = ContentValues().apply {
                put(columnName, value)
            }

            db.update("folders", contentValues, "id = ?", arrayOf(folderId.toString()))
        }
    }
}
