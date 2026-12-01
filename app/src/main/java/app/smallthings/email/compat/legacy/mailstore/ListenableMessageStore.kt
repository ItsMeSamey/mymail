package app.smallthings.email.compat.legacy.mailstore

import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.smallthings.email.feature.mail.folder.api.FolderDetails

@Suppress("TooManyFunctions")
class ListenableMessageStore(
    private val messageStore: MessageStore,
    mainImmediateDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : MessageStore by messageStore {
    private val scope = CoroutineScope(SupervisorJob() + mainImmediateDispatcher)
    private val folderSettingsListener = CopyOnWriteArraySet<FolderSettingsChangedListener>()

    override fun createFolders(folders: List<CreateFolderInfo>): Set<Long> {
        return messageStore.createFolders(folders).also {
            notifyFolderSettingsChanged()
        }
    }

    override fun deleteFolders(folderServerIds: List<String>) {
        messageStore.deleteFolders(folderServerIds)
        notifyFolderSettingsChanged()
    }

    override fun updateFolderSettings(folderDetails: FolderDetails) {
        messageStore.updateFolderSettings(folderDetails)
        notifyFolderSettingsChanged()
    }

    override fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? = messageStore.setFolderSettingIfCurrent(folderId, revision, setting, value, admit).also {
        if (it?.changed == true) notifyFolderSettingsChanged()
    }

    override fun setVisible(folderId: Long, visible: Boolean) {
        messageStore.setVisible(folderId, visible)
        notifyFolderSettingsChanged()
    }

    override fun setInTopGroup(folderId: Long, inTopGroup: Boolean) {
        messageStore.setInTopGroup(folderId, inTopGroup)
        notifyFolderSettingsChanged()
    }

    override fun setSyncEnabled(folderId: Long, enable: Boolean) {
        messageStore.setSyncEnabled(folderId, enable)
        notifyFolderSettingsChanged()
    }

    override fun setPushEnabled(folderId: Long, enable: Boolean) {
        messageStore.setPushEnabled(folderId, enable)
        notifyFolderSettingsChanged()
    }

    override fun setNotificationsEnabled(folderId: Long, enable: Boolean) {
        messageStore.setNotificationsEnabled(folderId, enable)
        notifyFolderSettingsChanged()
    }

    override fun setPushDisabled() {
        messageStore.setPushDisabled()
        notifyFolderSettingsChanged()
    }

    fun addFolderSettingsChangedListener(listener: FolderSettingsChangedListener) {
        folderSettingsListener.add(listener)
    }

    fun removeFolderSettingsChangedListener(listener: FolderSettingsChangedListener) {
        folderSettingsListener.remove(listener)
    }

    private fun notifyFolderSettingsChanged() {
        scope.launch {
            for (listener in folderSettingsListener) {
                listener.onFolderSettingsChanged()
            }
        }
    }
}

fun interface FolderSettingsChangedListener {
    suspend fun onFolderSettingsChanged()
}
