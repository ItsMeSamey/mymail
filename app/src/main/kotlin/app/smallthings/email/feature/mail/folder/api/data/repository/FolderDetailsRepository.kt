package app.smallthings.email.feature.mail.folder.api.data.repository

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.outcome.Outcome

public interface FolderDetailsRepository {
    /**
     * Returns a [FolderDetails] for the given [accountId] and [folderId].
     *
     * @param accountId The account identifier.
     * @param folderId The folder identifier.
     */
    public suspend fun findById(accountId: AccountId, folderId: Long): Outcome<FolderDetails?, FolderError>

    /**
     * Updates the folder details for the given [accountId].
     *
     * @param accountId The account identifier.
     * @param folderDetails The folder details to update.
     */
    public suspend fun update(accountId: AccountId, folderDetails: FolderDetails): Outcome<Unit, FolderError>

    /**
     * Partially updates a folder details for the given [accountId].
     *
     * @param accountId The account identifier.
     * @param partialUpdate The folder details to update; null fields will be ignored.
     */
    public suspend fun update(
        accountId: AccountId,
        partialUpdate: PartialUpdatableFolderDetails,
    ): Outcome<Unit, FolderError>
}

public data class PartialUpdatableFolderDetails(
    val folderId: Long,
    val syncEnabled: Boolean? = null,
    val visible: Boolean? = null,
    val notificationsEnabled: Boolean? = null,
    val isPushEnabled: Boolean? = null,
    val inTopGroup: Boolean? = null,
)

public interface FolderQueryRepository {
    /**
     * Returns a [Folder] for the given [accountId] and [folderId].
     *
     * @param accountId The account identifier.
     * @param folderId The folder identifier.
     */
    public suspend fun findById(accountId: AccountId, folderId: Long): Outcome<Folder?, FolderError>

    /**
     * Returns the server ID for the given [accountId] and [folderId].
     *
     * @param accountId The account identifier.
     * @param folderId The folder identifier.
     */
    public suspend fun findFolderServerIdById(
        accountId: AccountId,
        folderId: Long,
    ): Outcome<FolderServerId?, FolderError>

    /**
     * Returns the folder ID for the given [accountId] and [folderServerId].
     *
     * @param accountId The account identifier.
     * @param folderServerId The folder server identifier.
     */
    public suspend fun findIdByServerId(
        accountId: AccountId,
        folderServerId: FolderServerId,
    ): Outcome<Long?, FolderError>

    /**
     * Returns `true` if the folder with [folderId] is present for the given [accountId].
     *
     * @param accountId The account identifier.
     * @param folderId The folder identifier.
     */
    public suspend fun isPresent(accountId: AccountId, folderId: Long): Boolean
}

public interface PushFolderTrackingRepository {
    public fun observeEnabled(
        accountId: AccountId,
    ): Flow<Outcome<Boolean, FolderError>>

    public suspend fun isEnabled(accountId: AccountId): Outcome<Boolean, FolderError>

    public suspend fun disable(
        accountId: AccountId,
    ): Outcome<Unit, FolderError>
}

public interface PushFoldersQueryRepository {
    /**
     * Returns a [Flow] of [RemoteFolder]s for the given [accountId] that should be used for push.
     *
     * @param accountId The account identifier.
     */
    public fun observeAllByAccountId(accountId: AccountId): Flow<Outcome<List<RemoteFolder>, FolderError>>

    /**
     * Returns a list of [RemoteFolder]s for the given [accountId] that should be used for push.
     *
     * @param accountId The account identifier.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}

public interface RemoteFolderDetailsRepository {
    /**
     * Returns a list of [FolderDetails] of a [RemoteFolder] for the given [accountId].
     *
     * @param accountId The account identifier.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError>

    /** Compact remote identities, in store order. An empty catalog returns an empty list. */
    public suspend fun getPushByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}

public interface RemoteFolderQueryRepository {
    /**
     * Returns a list of [RemoteFolder]s for the given [accountId].
     *
     * @param accountId The account identifier.
     * @throws MessagingException if there's a problem accessing the folders.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}
