package app.smallthings.email.feature.account.storage.legacy

import androidx.annotation.Discouraged
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

/**
 * Represents a storage handler for a specific data type.
 *
 * @param T The type of data that this handler can handle.
 */
@Discouraged(
    message = "This interface is only used to encapsulate the [LegacyAccount] storage handling.",
)
interface StorageHandler<T> {

    /**
     * Loads the data from the storage into the provided object.
     *
     * @param accountId The object to load for the given accountId.
     * @param storage The storage to load the data from.
     * @return The loaded data.
     */
    fun load(accountId: AccountId, storage: Storage): T

    /**
     * Saves the data from the provided object to the storage.
     *
     * @param data The object to save the data from.
     * @param storage The storage to save the data to.
     * @param editor The storage editor to use for saving the data.
     */
    fun save(data: T, storage: Storage, editor: StorageEditor)

    /**
     * Deletes the data from the storage.
     *
     * @param accountId The data to delete for the given accountId.
     * @param storage The storage to delete the data from.
     * @param editor The storage editor to use for deleting the data.
     */
    fun delete(accountId: AccountId, storage: Storage, editor: StorageEditor)
}

interface AccountStorageHandler : StorageHandler<LegacyAccount> {
    fun needsPrivacyInitialization(accountId: AccountId, storage: Storage): Boolean = false

    /** Writes only missing mailbox privacy defaults; caller commits before loading. */
    fun initializePrivacySettings(accountId: AccountId, storage: Storage, editor: StorageEditor): Boolean = false
}

interface ProfileDtoStorageHandler : StorageHandler<ProfileDto>

interface AvatarDtoStorageHandler : StorageHandler<AvatarDto>
