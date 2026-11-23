package app.smallthings.email.legacy.mailstore

interface BackendFoldersRefreshListener {
    fun onBeforeFolderListRefresh()
    suspend fun onAfterFolderListRefresh()
}
