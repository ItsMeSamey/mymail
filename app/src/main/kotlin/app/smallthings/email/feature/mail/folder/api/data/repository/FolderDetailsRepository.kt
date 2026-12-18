package app.smallthings.email.feature.mail.folder.api.data.repository

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError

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
