package app.smallthings.email.feature.account.storage.profile

import app.smallthings.email.feature.account.Account
import app.smallthings.email.feature.account.AccountId

data class AvatarDto(
    val accountId: AccountId,
    val avatarType: AvatarTypeDto,
    val avatarMonogram: String?,
    val avatarImageUri: String?,
    val avatarIconName: String?,
) {
    companion object {
        /** placeholder image uri in case avatarType equals image but no actual image was selected yet */
        const val PLACEHOLDER_IMAGE_URI = "avatar_placeholder_uri"
    }
}

enum class AvatarTypeDto {
    MONOGRAM,
    IMAGE,
    ICON,
}

data class ProfileDto(
    override val id: AccountId,
    val name: String,
    val color: Int,
    val avatar: AvatarDto,
) : Account
