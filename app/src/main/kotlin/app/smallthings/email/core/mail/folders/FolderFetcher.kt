package app.smallthings.email.legacy.mail.folders

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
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

/**
 * Thrown by [FolderFetcher] in case of an error.
 */
class FolderFetcherException(
    cause: Throwable,
    val messageFromServer: String? = null,
) : RuntimeException(cause.message, cause)

data class RemoteFolder(
    val serverId: FolderServerId,
    val displayName: String,
    val type: FolderType,
)
