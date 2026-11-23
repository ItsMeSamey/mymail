package app.smallthings.email.legacy.fixture

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

object SqliteTestAccounts {

    val ACCOUNT_ID = AccountIdFactory.create()
    const val ACCOUNT_EMAIL = "sender@example.test"

    val ACCOUNT = LegacyAccount(
        id = ACCOUNT_ID,
        name = "fake",
        email = ACCOUNT_EMAIL,
        profile = ProfileDto(
            id = ACCOUNT_ID,
            name = "fake",
            color = -1,
            avatar = AvatarDto(
                accountId = ACCOUNT_ID,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "FA",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        ),
        incomingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "mail.example.test",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = null,
            clientCertificateAlias = null,
        ),
        outgoingServerSettings = ServerSettings(
            type = Protocols.SMTP,
            host = "mail.example.test",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = null,
            clientCertificateAlias = null,
        ),
        identities = listOf(Identity(email = ACCOUNT_EMAIL)),
    )

    @JvmStatic
    @JvmOverloads
    fun create(
        id: AccountId = ACCOUNT_ID,
        sentFolderId: Long? = null,
        remoteSearchNumResults: Int = 0,
    ): LegacyAccount = ACCOUNT.copy(
        id = id,
        profile = ACCOUNT.profile.copy(id = id, avatar = ACCOUNT.profile.avatar.copy(accountId = id)),
        sentFolderId = sentFolderId,
        remoteSearchNumResults = remoteSearchNumResults,
    )
}
