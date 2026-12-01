package app.smallthings.email.feature.account.storage.legacy

import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.ProfileDto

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
