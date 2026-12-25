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

object FakeAccountData {

    const val ACCOUNT_ID_RAW = "bc722927-9197-417d-919e-6fd702038de1"
    val ACCOUNT_ID = AccountIdFactory.of(ACCOUNT_ID_RAW)
    const val ACCOUNT_ID_OTHER_RAW = "c2890a43-0f54-4a69-a0af-bdfce8d831ad"
    val ACCOUNT_ID_OTHER = AccountIdFactory.of(ACCOUNT_ID_OTHER_RAW)
}
