package app.smallthings.email.legacy.mailstore

import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater

/**
 * Update special folders when folders are added, removed, or changed.
 */
class SpecialFolderBackendFoldersRefreshListener(
    private val specialFolderUpdater: SpecialFolderUpdater,
) : BackendFoldersRefreshListener {

    override fun onBeforeFolderListRefresh() = Unit

    override suspend fun onAfterFolderListRefresh() {
        specialFolderUpdater.updateSpecialFoldersSync()
    }
}
