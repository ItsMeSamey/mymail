package app.smallthings.email.legacy.ui.managefolders

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceDataStore
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.helper.SingleLiveEvent

internal class FolderSettingsDataStore(
    private val writer: FolderSettingsWriter,
    private val accountId: AccountId,
    folder: FolderDetails,
) : PreferenceDataStore() {
    private val folderId = folder.folder.id
    private val owners = arrayOfNulls<Any>(5)
    private val frame = folder.bits().let { intArrayOf(it, 0, it, 0, 0, 0, 0, -1, 0) }
    private val writeUpdates = MutableLiveData<Unit>()
    val updates: LiveData<Unit> = writeUpdates
    private val writeFailures = SingleLiveEvent<Unit>()
    val saveFailures: LiveData<Unit> = writeFailures

    private fun slot(key: String?) = when (key) {
        "folder_settings_in_top_group" -> 0
        "folder_settings_sync" -> 1
        "folder_settings_notifications" -> 2
        "folder_settings_push" -> 3
        "folder_settings_visible" -> 4
        else -> error("Unknown key: $key")
    }

    private fun FolderDetails.bits(): Int =
        (if (isInTopGroup) 1 else 0) or (if (isSyncEnabled) 2 else 0) or
            (if (isNotificationsEnabled) 4 else 0) or (if (isPushEnabled) 8 else 0) or (if (isVisible) 16 else 0)

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        frame[2] and (1 shl slot(key)) != 0

    fun refresh(details: FolderDetails) {
        check(details.folder.id == folderId)
        publish(FolderRoleBackend.folderToggles(frame, event = 0, snapshot = details.bits()))
    }

    private fun publish(effects: Int) {
        if (effects and 1 != 0) writeUpdates.value = Unit
        if (effects and 2 != 0) writeFailures.value = Unit
    }

    override fun putBoolean(key: String?, value: Boolean) {
        val index = slot(requireNotNull(key))
        val update = when (index) {
            0 -> PartialUpdatableFolderDetails(folderId, inTopGroup = value)
            1 -> PartialUpdatableFolderDetails(folderId, syncEnabled = value)
            2 -> PartialUpdatableFolderDetails(folderId, notificationsEnabled = value)
            3 -> PartialUpdatableFolderDetails(folderId, isPushEnabled = value)
            4 -> PartialUpdatableFolderDetails(folderId, visible = value)
            else -> error("Unknown key: $key")
        }

        val ticket = Any()
        FolderRoleBackend.folderToggles(frame, 1, index, value)
        owners[index] = ticket
        writer.save(accountId, update) { result ->
            val effects = FolderRoleBackend.folderToggles(
                frame, 2, index, result.saved, owners[index] === ticket, result.details?.bits() ?: -1,
            )
            if (effects and 4 != 0) owners[index] = null
            publish(effects)
        }
    }
}
