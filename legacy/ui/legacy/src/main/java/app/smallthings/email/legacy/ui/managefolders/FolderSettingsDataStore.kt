package app.smallthings.email.legacy.ui.managefolders

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceDataStore
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.helper.SingleLiveEvent

internal class FolderSettingsDataStore(
    private val writer: FolderSettingsWriter,
    private val accountId: AccountId,
    private var folder: FolderDetails,
) : PreferenceDataStore() {
    private val pending = mutableMapOf<String, PendingChange>()
    private val writeUpdates = MutableLiveData<Unit>()
    val updates: LiveData<Unit> = writeUpdates
    private val writeFailures = SingleLiveEvent<Unit>()
    val saveFailures: LiveData<Unit> = writeFailures

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        key?.let { pending[it] }?.let { return it.value }
        return when (key) {
            "folder_settings_in_top_group" -> folder.isInTopGroup
            "folder_settings_sync" -> folder.isSyncEnabled
            "folder_settings_notifications" -> folder.isNotificationsEnabled
            "folder_settings_push" -> folder.isPushEnabled
            "folder_settings_visible" -> folder.isVisible
            else -> error("Unknown key: $key")
        }
    }

    override fun putBoolean(key: String?, value: Boolean) {
        val settingKey = requireNotNull(key)
        val folderId = folder.folder.id
        val update = when (settingKey) {
            "folder_settings_in_top_group" -> PartialUpdatableFolderDetails(folderId, inTopGroup = value)
            "folder_settings_sync" -> PartialUpdatableFolderDetails(folderId, syncEnabled = value)
            "folder_settings_notifications" -> PartialUpdatableFolderDetails(folderId, notificationsEnabled = value)
            "folder_settings_push" -> PartialUpdatableFolderDetails(folderId, isPushEnabled = value)
            "folder_settings_visible" -> PartialUpdatableFolderDetails(folderId, visible = value)
            else -> error("Unknown key: $key")
        }

        val change = PendingChange(value)
        pending[settingKey] = change
        writer.save(accountId, update) { result ->
            result.details?.let { folder = it }
            if (pending[settingKey] === change) {
                pending.remove(settingKey)
                val committedValue = getBoolean(settingKey, defValue = false)
                if (!result.saved || committedValue != value) {
                    writeUpdates.value = Unit
                }
                if (!result.saved) writeFailures.value = Unit
            }
        }
    }

    private class PendingChange(val value: Boolean)
}
