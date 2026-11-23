package app.smallthings.email.legacy.mail.folders

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

/**
 * Fetches the list of folders from a server.
 *
 * @throws FolderFetcherException in case of an error
 */
fun interface FolderFetcher {
    fun getFolders(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): List<RemoteFolder>
}
