package app.smallthings.email.feature.account.avatar.data

import com.eygraber.uri.Uri
import app.smallthings.email.feature.account.AccountId

internal interface AvatarDataContract {

    interface DataSource {

        interface LocalAvatarImage {
            suspend fun update(id: AccountId, imageUri: Uri): Uri

            suspend fun delete(id: AccountId)

            suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?)

            suspend fun discard(id: AccountId, imageUri: Uri)

            companion object {
                const val DIRECTORY_NAME = "account_avatars"
            }
        }
    }
}
