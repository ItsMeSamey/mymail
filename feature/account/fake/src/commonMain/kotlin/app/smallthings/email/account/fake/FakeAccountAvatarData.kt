package app.smallthings.email.account.fake

import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar

object FakeAccountAvatarData {

    const val AVATAR_IMAGE_URI = "https://example.com/avatar.png"

    val ACCOUNT_AVATAR = Avatar.Image(
        accountId = AccountIdFactory.create(),
        uri = AVATAR_IMAGE_URI,
    )
}
