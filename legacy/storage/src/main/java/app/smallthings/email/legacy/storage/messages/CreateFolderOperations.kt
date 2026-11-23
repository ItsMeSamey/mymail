package app.smallthings.email.legacy.storage.messages

import android.content.ContentValues
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.toDatabaseFolderType
import app.smallthings.email.feature.account.AccountId

internal class CreateFolderOperations(
    private val lockableDatabase: LockableDatabase,
    private val accountId: AccountId,
) {
    fun createFolders(folders: List<CreateFolderInfo>): Set<Long> = buildSet {
        lockableDatabase.execute(true) { db ->
            for (folder in folders) {
                val folderSettings = folder.settings
                val values = ContentValues().apply {
                    put("name", folder.name.replace("\\[(Gmail|Google Mail)]/".toRegex(), ""))
                    put("visible_limit", folderSettings.visibleLimit)
                    put("top_group", folderSettings.inTopGroup)
                    put("sync_enabled", folderSettings.isSyncEnabled)
                    put("push_enabled", folderSettings.isPushEnabled)
                    put("visible", folderSettings.isVisible)
                    put("notifications_enabled", folderSettings.isNotificationsEnabled)
                    put("server_id", folder.serverId)
                    put("local_only", false)
                    put("type", folder.type.toDatabaseFolderType())
                    put("account_id", accountId.toString())
                }

                db.insert("folders", null, values)
                    .takeIf { it != -1L }
                    ?.let(::add)
            }
        }
    }
}
