package app.smallthings.email.account.fake

import app.smallthings.email.account.fake.FakeAccountAvatarData.ACCOUNT_AVATAR
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile

object FakeAccountProfileData {

    const val PROFILE_NAME = "AccountProfileName"
    const val PROFILE_COLOR = 0xFF0000

    fun createAccountProfile(
        id: AccountId = FakeAccountData.ACCOUNT_ID,
        name: String = PROFILE_NAME,
        color: Int = PROFILE_COLOR,
        avatar: Avatar = ACCOUNT_AVATAR,
    ): AccountProfile {
        return AccountProfile(
            id = id,
            name = name,
            color = color,
            avatar = avatar,
        )
    }
}
