package app.smallthings.email.feature.account.avatar

import com.eygraber.uri.Uri
import app.smallthings.email.feature.account.AccountId

/**
 * Repository for managing avatar images.
 */
interface AvatarImageRepository {

    /**
     * Stages a new avatar image without removing the currently published image.
     *
     * @param id The ID of the account.
     * @param imageUri The new avatar image uri.
     * @return The URI to publish in the account profile before calling [deleteUnused].
     */
    suspend fun update(id: AccountId, imageUri: Uri): Uri

    /**
     * Deletes managed avatar images after the account metadata has been removed.
     */
    suspend fun delete(id: AccountId)

    /** Removes unused managed images after the profile has been persisted. */
    suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?)

    /** Deletes a managed image produced by [update] after the caller confirms it is unpublished. */
    suspend fun discard(id: AccountId, imageUri: Uri)
}
