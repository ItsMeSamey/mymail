package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

class FakeFolderFetcher(
    private val folders: List<RemoteFolder> = emptyList(),
) : FolderFetcher {
    override fun getFolders(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): List<RemoteFolder> = folders
}
