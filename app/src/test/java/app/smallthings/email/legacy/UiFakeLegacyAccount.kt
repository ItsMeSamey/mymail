package app.smallthings.email.legacy

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

object UiFakeLegacyAccount {

    fun create(
        id: AccountId = ACCOUNT_ID,
        name: String = "test",
        email: String = "test@example.com",
        identities: List<Identity> = emptyList(),
        trashFolderId: Long? = null,
        spamFolderId: Long? = null,
        archiveFolderId: Long? = null,
    ): LegacyAccount = LegacyAccount(
        id = id,
        name = name,
        email = email,
        profile = ProfileDto(
            id = id,
            name = name,
            color = -1,
            avatar = AvatarDto(
                accountId = id,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "TE",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        ),
        incomingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "host",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
        outgoingServerSettings = ServerSettings(
            type = Protocols.SMTP,
            host = "host",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
        identities = identities,
        trashFolderId = trashFolderId,
        spamFolderId = spamFolderId,
        archiveFolderId = archiveFolderId,
    )
}
