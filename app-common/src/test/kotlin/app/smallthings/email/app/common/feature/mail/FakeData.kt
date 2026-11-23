package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.account.fake.FakeAccountData
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

object FakeData {
    val legacyAccount = LegacyAccount(
        id = FakeAccountData.ACCOUNT_ID,
        name = "user@example.com",
        profile = ProfileDto(
            id = FakeAccountData.ACCOUNT_ID,
            name = "user@example.com",
            color = 0,
            avatar = AvatarDto(
                accountId = FakeAccountData.ACCOUNT_ID,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "us",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        ),
        identities = listOf(Identity(email = "user@example.com")),
        email = "user@example.com",
        deletePolicy = DeletePolicy.NEVER,
        incomingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
        outgoingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
    )
}
