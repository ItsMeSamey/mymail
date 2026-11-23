package app.smallthings.email.feature.account.settings.impl.domain.usecase

import com.eygraber.uri.Uri
import com.eygraber.uri.Url
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.AvatarImageRepository

class FakeAvatarImageRepository(
    initialAvatarUri: Uri? = null,
) : AvatarImageRepository {

    private var currentAvatarUri = initialAvatarUri

    override suspend fun update(
        id: AccountId,
        imageUri: Uri,
    ): Uri {
        currentAvatarUri = imageUri
        return Url.parse("https://fake.storage/$id.jpg")
    }

    override suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?) = Unit

    override suspend fun discard(id: AccountId, imageUri: Uri) = Unit

    override suspend fun delete(id: AccountId) {
        currentAvatarUri = null
    }
}
