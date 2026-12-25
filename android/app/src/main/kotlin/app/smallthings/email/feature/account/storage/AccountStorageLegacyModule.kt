package app.smallthings.email.feature.account.storage

import androidx.annotation.Discouraged
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.mapper.AccountProfileDataMapper
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.feature.account.storage.mapper.DefaultAccountProfileDataMapper
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import org.koin.dsl.module

val featureAccountStorageLegacyModule = module {
    factory<AvatarDataMapper> {
        DefaultAvatarDataMapper()
    }

    factory<AccountProfileDataMapper> {
        DefaultAccountProfileDataMapper(
            avatarMapper = get(),
        )
    }

    factory { ServerSettingsDtoSerializer() }

    factory<AvatarDtoStorageHandler> {
        LegacyAvatarDtoStorageHandler()
    }

    factory<ProfileDtoStorageHandler> {
        LegacyProfileDtoStorageHandler(
            avatarDtoStorageHandler = get(),
        )
    }

    single<AccountStorageHandler> {
        LegacyAccountStorageHandler(
            serverSettingsDtoSerializer = get(),
            profileDtoStorageHandler = get(),
            logger = get(),
        )
    }
}

/**
 * Generates keys for account storage.
 */
class AccountKeyGenerator(
    private val id: AccountId,
) {

    /**
     * Creates a key by combining account ID with the specified key.
     *
     * @param key The key to combine with the account ID.
     * @throws IllegalArgumentException if the key is empty.
     */
    fun create(key: String): String {
        require(key.isNotEmpty()) { "Key must not be empty" }
        return "$id.$key"
    }
}

class LegacyAvatarDtoStorageHandler : AvatarDtoStorageHandler {

    override fun load(
        accountId: AccountId,
        storage: Storage,
    ): AvatarDto {
        val keyGen = AccountKeyGenerator(accountId)

        return AvatarDto(
            accountId = accountId,
            avatarType = storage.getEnumOrDefault(keyGen.create(KEY_AVATAR_TYPE), AvatarTypeDto.MONOGRAM),
            avatarMonogram = storage.getStringOrNull(keyGen.create(KEY_AVATAR_MONOGRAM)),
            avatarImageUri = storage.getStringOrNull(keyGen.create(KEY_AVATAR_IMAGE_URI)),
            avatarIconName = storage.getStringOrNull(keyGen.create(KEY_AVATAR_ICON_NAME)),
        )
    }

    override fun save(
        data: AvatarDto,
        storage: Storage,
        editor: StorageEditor,
    ) {
        val keyGen = AccountKeyGenerator(data.accountId)

        with(data) {
            editor.putEnum(keyGen.create(KEY_AVATAR_TYPE), avatarType)
            editor.putString(keyGen.create(KEY_AVATAR_MONOGRAM), avatarMonogram)
            editor.putString(keyGen.create(KEY_AVATAR_IMAGE_URI), avatarImageUri)
            editor.putString(keyGen.create(KEY_AVATAR_ICON_NAME), avatarIconName)
        }
    }

    override fun delete(
        accountId: AccountId,
        storage: Storage,
        editor: StorageEditor,
    ) {
        val keyGen = AccountKeyGenerator(accountId)

        editor.remove(keyGen.create(KEY_AVATAR_TYPE))
        editor.remove(keyGen.create(KEY_AVATAR_MONOGRAM))
        editor.remove(keyGen.create(KEY_AVATAR_IMAGE_URI))
        editor.remove(keyGen.create(KEY_AVATAR_ICON_NAME))
    }

    private companion object Companion {
        const val KEY_AVATAR_TYPE = "avatarType"
        const val KEY_AVATAR_MONOGRAM = "avatarMonogram"
        const val KEY_AVATAR_IMAGE_URI = "avatarImageUri"
        const val KEY_AVATAR_ICON_NAME = "avatarIconName"
    }
}

class LegacyProfileDtoStorageHandler(
    private val avatarDtoStorageHandler: AvatarDtoStorageHandler,
) : ProfileDtoStorageHandler {

    override fun load(
        accountId: AccountId,
        storage: Storage,
    ): ProfileDto {
        val keyGen = AccountKeyGenerator(accountId)

        val avatar = avatarDtoStorageHandler.load(accountId, storage)

        val profileDto = ProfileDto(
            id = accountId,
            name = storage.getStringOrDefault(keyGen.create(KEY_NAME), ""),
            color = storage.getInt(keyGen.create(KEY_COLOR), AccountDefaultsProvider.COLOR),
            avatar = avatar,
        )

        return profileDto
    }

    override fun save(
        data: ProfileDto,
        storage: Storage,
        editor: StorageEditor,
    ) {
        val keyGen = AccountKeyGenerator(data.id)

        with(data) {
            editor.putString(keyGen.create(KEY_NAME), name)
            editor.putInt(keyGen.create(KEY_COLOR), color)
        }

        avatarDtoStorageHandler.save(data.avatar, storage, editor)
    }

    override fun delete(
        accountId: AccountId,
        storage: Storage,
        editor: StorageEditor,
    ) {
        val keyGen = AccountKeyGenerator(accountId)

        editor.remove(keyGen.create(KEY_NAME))
        editor.remove(keyGen.create(KEY_COLOR))

        avatarDtoStorageHandler.delete(accountId, storage, editor)
    }

    private companion object Companion {
        const val KEY_COLOR = "chipColor"
        const val KEY_NAME = "description"
    }
}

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
